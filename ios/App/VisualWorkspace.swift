import SwiftUI
import UIKit
import AVFoundation
import CRADELCore

private let visualSystem = """
You are CRADEL in a visual workspace. Reply ONLY as JSON: {"message":"short response","state":{},"shapes":[]}.
Keep a compact state object for the activity and turn; use prior state and don't invent unseen moves.
Return the complete new scene. Draw at most 120 ordered shapes, coordinates 0..1 from top left.
Shapes: line {"type":"line","x":0,"y":0,"x2":1,"y2":1,"color":"#FFFFFF"};
rect {"type":"rect","x":0,"y":0,"x2":1,"y2":1,"fill":false,"color":"#FFFFFF"};
circle {"type":"circle","x":0.5,"y":0.5,"radius":0.1,"fill":false,"color":"#FFFFFF"};
curve {"type":"curve","x":0,"y":0,"cx":0.5,"cy":0.1,"x2":1,"y2":1,"color":"#FFFFFF"};
text {"type":"text","x":0.2,"y":0.2,"text":"Hello","color":"#FFFFFF"}.
A tap reports normalized coordinates. Only claim to see a camera image when one is supplied.
Never claim to control other apps. Ask when uncertain.
"""

struct VisualWorkspace: View {
    @EnvironmentObject var settings: SettingsStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var camera = VisualCamera()
    @StateObject private var speech = SpeechInput()
    @State private var synthesizer = AVSpeechSynthesizer()
    @State private var draft: String
    @State private var scene: VisualScene?
    @State private var history: [String] = []
    @State private var error: String?
    @State private var busy = false
    @State private var streaming = false
    @State private var cameraConsent = false
    @State private var voiceReplies = true
    @State private var lastSpoken = ""
    @State private var period: UInt64 = 4
    @State private var requestTask: Task<Void, Never>?
    @State private var liveTask: Task<Void, Never>?
    @State private var opened = false
    let requestCamera: Bool

    init(initialPrompt: String = "", requestCamera: Bool = false) {
        _draft = State(initialValue: initialPrompt)
        self.requestCamera = requestCamera
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 8) {
                Text("Camera preview stays in CRADEL. Send with camera or Start live shares frames with your configured model provider, which may be remote.")
                    .font(.caption).foregroundStyle(.secondary)
                HStack {
                    Button(camera.running ? "Turn camera off" : "Turn camera on") {
                        if camera.running { stopLive(); camera.stop() }
                        else { Task { await camera.start() } }
                    }
                    if camera.message != nil {
                        Button("Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                    }
                    Spacer()
                    if busy { ProgressView() }
                }
                if let message = camera.message { Text(message).font(.caption).foregroundStyle(.red) }
                GeometryReader { proxy in
                    ZStack {
                        Color(.secondarySystemBackground)
                        if camera.running { CameraPreview(session: camera.session).clipped() }
                        SceneDrawing(scene: scene)
                    }
                    .contentShape(Rectangle())
                    .gesture(SpatialTapGesture().onEnded { tap in
                        guard proxy.size.width > 0, proxy.size.height > 0 else { return }
                        if camera.running && !cameraConsent { error = "Choose Send with camera or Start live first."; return }
                        let x = min(1, max(0, tap.location.x / proxy.size.width))
                        let y = min(1, max(0, tap.location.y / proxy.size.height))
                        send("I tapped x=\(String(format: "%.3f", x)) y=\(String(format: "%.3f", y)). Continue our activity.", camera: camera.running)
                    })
                }.frame(minHeight: 160, maxHeight: .infinity).clipped()
                Text(scene?.message ?? "Ask CRADEL to draw or play.").frame(maxWidth: .infinity, alignment: .leading)
                if let error { Text(error).font(.caption).foregroundStyle(.red) }
                if let speechError = speech.error { Text(speechError).font(.caption).foregroundStyle(.red) }
                TextField("Ask or describe an activity", text: $draft, axis: .vertical)
                    .textFieldStyle(.roundedBorder).lineLimit(1...3)
                HStack {
                    Button(speech.recording ? "Finish speaking" : "Speak") {
                        synthesizer.stopSpeaking(at: .immediate)
                        if speech.recording { speech.finishAudio() }
                        else { Task { await speech.start(localOnly: settings.localOnly) } }
                    }
                    Button(camera.running ? "Send with camera" : "Draw / send") {
                        cameraConsent = camera.running
                        send(draft, camera: camera.running)
                    }.disabled(busy || draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Button(streaming ? "Stop live" : "Start live") {
                        if streaming { stopLive() } else { startLive() }
                    }.disabled(!streaming && (!camera.running || draft.isEmpty))
                }.font(.subheadline)
                HStack {
                    Button(voiceReplies ? "Voice replies on" : "Voice replies off") { voiceReplies.toggle(); if !voiceReplies { synthesizer.stopSpeaking(at: .immediate) } }
                    Spacer()
                    Button("Live: \(period)s") { period = period == 4 ? 8 : 4 }
                }.font(.caption)
                Text(streaming ? "Live sends sampled frames, one request at a time; slow models take longer." : "Not live. Camera frames are not sent until you choose to share them.")
                    .font(.caption2).foregroundStyle(.secondary)
            }
            .padding()
            .navigationTitle("Visual workspace")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .navigationBarTrailing) { Button("Done") { dismiss() } } }
        }
        .task {
            guard !opened else { return }
            opened = true
            if requestCamera { await camera.start() }
            else if !draft.isEmpty { send(draft, camera: false) }
        }
        .onChange(of: speech.transcript) { value in draft = value }
        .onChange(of: speech.finalTranscript) { value in
            guard !value.isEmpty else { return }
            if camera.running && !cameraConsent {
                error = "Choose Send with camera before sharing a camera frame."
            } else {
                let previous = requestTask
                previous?.cancel()
                requestTask = Task {
                    await previous?.value
                    await perform(value, camera: camera.running)
                }
            }
        }
        .onChange(of: scenePhase) { phase in if phase == .background { shutdown() } }
        .onDisappear { shutdown() }
    }

    private func send(_ text: String, camera useCamera: Bool) {
        guard !busy, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        requestTask = Task { await perform(text, camera: useCamera) }
    }
    @MainActor private func perform(_ text: String, camera useCamera: Bool) async {
        guard !busy else { return }
        let frame = useCamera ? camera.frame() : nil
        if useCamera && frame == nil { error = "Camera isn't ready. Wait for the preview and try again."; stopLive(); return }
        busy = true; error = nil
        defer { busy = false }
        let prompt = "Recent turns: \(history.joined(separator: " | "))\nPrevious scene: \(scene?.json ?? "{}")\nUser request: \(String(text.prefix(2000)))"
        do {
            let reply = try await settings.makeBackend().completeVisual(system: visualSystem, user: prompt, jpeg: frame)
            try Task.checkCancellation()
            guard let parsed = VisualSceneParser.parse(reply.text) else {
                error = "The model didn't return a valid drawing. Try a model that follows JSON instructions."
                streaming = false
                return
            }
            scene = parsed
            history.append("User: \(text.prefix(500)); CRADEL: \(parsed.message.prefix(500))")
            history = Array(history.suffix(4))
            if voiceReplies && parsed.message != lastSpoken && !parsed.message.isEmpty {
                lastSpoken = parsed.message
                synthesizer.stopSpeaking(at: .immediate)
                synthesizer.speak(AVSpeechUtterance(string: parsed.message))
            }
        } catch is CancellationError { }
        catch { self.error = error.localizedDescription; streaming = false }
    }
    private func startLive() {
        guard camera.running else { return }
        cameraConsent = true; streaming = true
        let instruction = draft
        liveTask = Task {
            while !Task.isCancelled && streaming {
                await perform(instruction + "\nObserve the latest frame and update only if useful.", camera: true)
                if !streaming { break }
                do { try await Task.sleep(nanoseconds: period * 1_000_000_000) } catch { break }
            }
        }
    }
    private func stopLive() { streaming = false; cameraConsent = false; liveTask?.cancel(); requestTask?.cancel() }
    private func shutdown() { stopLive(); camera.stop(); speech.cancel(); synthesizer.stopSpeaking(at: .immediate) }
}

private struct SceneDrawing: View {
    let scene: VisualScene?
    var body: some View {
        Canvas { context, size in
            for shape in scene?.shapes ?? [] {
                let color = Color(hex: shape.color)
                let a = CGPoint(x: CGFloat(shape.x) * size.width, y: CGFloat(shape.y) * size.height)
                let b = CGPoint(x: CGFloat(shape.x2) * size.width, y: CGFloat(shape.y2) * size.height)
                let unit = min(size.width, size.height)
                var path = Path()
                switch shape.type {
                case "line": path.move(to: a); path.addLine(to: b)
                case "curve": path.move(to: a); path.addQuadCurve(to: b, control: CGPoint(x: CGFloat(shape.cx) * size.width, y: CGFloat(shape.cy) * size.height))
                case "rect": path.addRect(CGRect(x: min(a.x,b.x), y: min(a.y,b.y), width: abs(b.x-a.x), height: abs(b.y-a.y)))
                case "circle": let r = CGFloat(shape.radius) * unit; path.addEllipse(in: CGRect(x: a.x-r, y: a.y-r, width: 2*r, height: 2*r))
                case "text": context.draw(Text(shape.text).foregroundColor(color), at: a, anchor: .topLeading)
                default: break
                }
                if shape.fill && (shape.type == "rect" || shape.type == "circle") { context.fill(path, with: .color(color)) }
                else { context.stroke(path, with: .color(color), lineWidth: CGFloat(shape.width) * unit) }
            }
        }.allowsHitTesting(false)
    }
}

private extension Color {
    init(hex: String) {
        let value = UInt64(hex.dropFirst(), radix: 16) ?? 0xFFFFFF
        self.init(red: Double((value >> 16) & 255) / 255, green: Double((value >> 8) & 255) / 255, blue: Double(value & 255) / 255)
    }
}
