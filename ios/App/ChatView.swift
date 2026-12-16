import SwiftUI

struct ChatView: View {
    @EnvironmentObject var session: SessionModel
    @EnvironmentObject var settings: SettingsStore
    @StateObject private var speech = SpeechInput()

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 10) {
                        ForEach(session.chat) { item in
                            ChatBubble(item: item)
                                .id(item.id)
                        }
                        Color.clear.frame(height: 1).id("bottom")
                    }
                    .padding()
                }
                .onChange(of: session.chat.count) { _ in
                    withAnimation { proxy.scrollTo("bottom", anchor: .bottom) }
                }
            }
            Divider()
            if let speechError = speech.error { Text(speechError).font(.caption).foregroundStyle(.red).padding(6) }
            if let question = session.pendingQuestion {
                answerBar(question: question)
                Divider()
            }
            inputBar
        }
        .sheet(isPresented: $session.showingVisual) {
            VisualWorkspace(initialPrompt: session.visualPrompt, requestCamera: session.visualCamera)
        }
        .onChange(of: speech.transcript) { session.input = $0 }
        .onChange(of: speech.finalTranscript) { if !$0.isEmpty { session.sendSpoken($0) } }
        .onDisappear { speech.cancel() }
        .navigationTitle("CRADEL")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// P0.2: the answer path for a paused run. Submitting starts a FRESH run that
    /// re-observes first — the interrupted run's steps are never replayed.
    private func answerBar(question: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("⏸ \(question)")
                .font(.footnote)
                .foregroundStyle(.secondary)
            HStack(spacing: 8) {
                TextField("Your answer…", text: $answerText)
                    .textFieldStyle(.roundedBorder)
                Button("Answer & resume") {
                    session.resumeWithAnswer(answerText)
                    answerText = ""
                }
                .buttonStyle(.borderedProminent)
                .disabled(answerText.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .padding(10)
        .background(.bar)
    }

    @State private var answerText = ""

    private var inputBar: some View {
        HStack(spacing: 8) {
            Button {
                if speech.recording { speech.finishAudio() }
                else { Task { await speech.start(localOnly: settings.localOnly) } }
            } label: { Image(systemName: speech.recording ? "stop.circle.fill" : "mic.circle.fill").font(.title2) }
            .accessibilityLabel(speech.recording ? "Finish speaking" : "Speak")
            TextField("Message — or task: …", text: $session.input, axis: .vertical)
                .textFieldStyle(.roundedBorder)
                .lineLimit(1...4)
                .onSubmit { session.send() }
            Button {
                session.send()
            } label: {
                if session.isBusy {
                    ProgressView()
                } else {
                    Image(systemName: "arrow.up.circle.fill")
                        .font(.title)
                }
            }
            .disabled(session.input.trimmingCharacters(in: .whitespaces).isEmpty || session.isBusy)
        }
        .padding(10)
        .background(.bar)
    }
}

struct ChatBubble: View {
    let item: ChatItem

    var body: some View {
        HStack {
            if item.kind == .user { Spacer(minLength: 40) }
            Text(item.text)
                .font(.callout)
                .foregroundStyle(color)
                .padding(10)
                .background(background)
                .clipShape(RoundedRectangle(cornerRadius: 12))
            if item.kind != .user { Spacer(minLength: 40) }
        }
    }

    private var color: Color {
        switch item.kind {
        case .user: return .primary
        case .assistant: return .primary
        case .ack: return .secondary
        case .notice: return .secondary
        case .error: return .red
        }
    }

    private var background: Color {
        switch item.kind {
        case .user: return Color.accentColor.opacity(0.25)
        case .error: return Color.red.opacity(0.1)
        case .ack, .notice: return Color(.secondarySystemBackground)
        case .assistant: return Color(.tertiarySystemBackground)
        }
    }
}
