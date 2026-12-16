import AVFoundation
import Speech
import SwiftUI

/// Explicit push-to-talk; no microphone access until the user taps Speak.
@MainActor
final class SpeechInput: ObservableObject {
    @Published var recording = false
    @Published var transcript = ""
    @Published var finalTranscript = ""
    @Published var error: String?
    private let engine = AVAudioEngine()
    private let recognizer = SFSpeechRecognizer()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var requestID = UUID()
    private var tapInstalled = false

    func start(localOnly: Bool) async {
        cancel()
        let id = UUID()
        requestID = id
        error = nil
        transcript = ""
        finalTranscript = ""
        let speech = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { continuation.resume(returning: $0) }
        }
        guard requestID == id else { return }
        guard speech == .authorized else { error = "Speech recognition is disabled in iOS Settings."; return }
        let mic = await withCheckedContinuation { continuation in
            AVAudioSession.sharedInstance().requestRecordPermission { continuation.resume(returning: $0) }
        }
        guard requestID == id else { return }
        guard mic else { error = "Microphone access is disabled in iOS Settings."; return }
        guard let recognizer, recognizer.isAvailable else { error = "Speech recognition is unavailable."; return }
        if localOnly && !recognizer.supportsOnDeviceRecognition {
            error = "On-device speech recognition is unavailable. Disable local-only to use the system recognizer."
            return
        }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)
            let input = engine.inputNode
            let req = SFSpeechAudioBufferRecognitionRequest()
            req.shouldReportPartialResults = true
            req.requiresOnDeviceRecognition = localOnly
            request = req
            let format = input.outputFormat(forBus: 0)
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in req.append(buffer) }
            tapInstalled = true
            engine.prepare()
            try engine.start()
            recording = true
            task = recognizer.recognitionTask(with: req) { [weak self] result, failure in
                Task { @MainActor [weak self] in
                    guard let self, self.requestID == id else { return }
                    if let result { self.transcript = result.bestTranscription.formattedString }
                    if result?.isFinal == true { self.finalTranscript = self.transcript }
                    if failure != nil || result?.isFinal == true {
                        if let failure { self.error = failure.localizedDescription }
                        self.finishAudio()
                    }
                }
            }
        } catch {
            finishAudio()
            self.error = error.localizedDescription
        }
    }

    func finishAudio() {
        if engine.isRunning { engine.stop() }
        if tapInstalled { engine.inputNode.removeTap(onBus: 0); tapInstalled = false }
        request?.endAudio()
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
    func cancel() {
        requestID = UUID()
        finishAudio()
        task?.cancel(); task = nil; request = nil
    }
}
