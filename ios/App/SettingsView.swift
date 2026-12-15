import SwiftUI
import CRADELProtocol
import CRADELCore

struct SettingsView: View {
    @EnvironmentObject var settings: SettingsStore
    @EnvironmentObject var session: SessionModel
    @State private var keyInput = ""
    @State private var testStatus = ""
    @State private var testing = false
    @State private var auditHealth = "checking…"

    var body: some View {
        Form {
            Section {
                TextField("Base URL", text: $settings.baseUrl)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                TextField("Model", text: $settings.modelName)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                SecureField("API key (Keychain only)", text: $keyInput)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Button("Save API key") {
                    settings.setApiKey(keyInput.trimmingCharacters(in: .whitespaces))
                    keyInput = ""
                    testStatus = "Key saved to Keychain."
                }
            } header: {
                Text("Model endpoint")
            } footer: {
                Text("Default is the local OpenAI-compatible server (http://127.0.0.1:8080/v1). The key never leaves the Keychain and is never logged.")
            }

            Section {
                Toggle("Local-only (block non-loopback endpoints)", isOn: $settings.localOnly)
                Toggle("Confirmations off (still asks for risky actions)", isOn: $settings.confirmationsOff)
            } footer: {
                Text("Turning confirmations OFF never allows: sensitive fields, non-http(s) URLs, Shortcuts execution, or anything the platform cannot actually do.")
            }

            Section {
                Button("Test connection") {
                    testing = true
                    testStatus = ""
                    let backend = settings.makeBackend()
                    Task {
                        do {
                            let reply = try await backend.complete(
                                system: "Reply with the single word: ok",
                                user: "ping", temperature: 0, maxTokens: 10)
                            testStatus = "✅ Connected — model replied: \(reply.text.prefix(40))"
                        } catch let failure as LlmFailure {
                            testStatus = "❌ \(failure.message)"
                        } catch {
                            testStatus = "❌ \(error.localizedDescription)"
                        }
                        testing = false
                    }
                }
                if testing { ProgressView() }
                if !testStatus.isEmpty {
                    Text(testStatus).font(.caption)
                }
            } header: {
                Text("Connection")
            }

            Section("Audit") {
                LabeledContent("Storage health") {
                    Text(auditHealth)
                        .font(.caption)
                        .foregroundStyle(auditHealth.hasPrefix("⚠") ? .red : .secondary)
                }
                Button("Export audit log (JSONL)") {
                    Task {
                        let json = await session.exportAudit()
                        let url = FileManager.default.temporaryDirectory
                            .appendingPathComponent("cradel-audit.jsonl")
                        try? json.data(using: .utf8)?.write(to: url)
                        testStatus = json.isEmpty ? "No audit events yet."
                            : "Wrote \(json.split(separator: "\n").count) events to \(url.lastPathComponent)."
                    }
                }
                Text("Audit events are append-only and record observed / proposed / approved / executed / verified as separate facts.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section("Status") {
                LabeledContent("Swift core") { Text("CRADELKit (tested in CI)") }
                LabeledContent("Device testing") { Text("Not yet run — see TEST_REPORT") }
                LabeledContent("ScreenCaptureKit") { Text("iOS 27 path, not implemented") }
            }
        }
        .navigationTitle("Settings")
        .task {
            let d = await session.auditDiagnostics()
            if d.writeFailures > 0 {
                auditHealth = "⚠ \(d.writeFailures) write failure(s): \(d.lastError ?? "unknown") — events may be missing from disk"
            } else {
                auditHealth = "ok — \(d.events) event(s) this session, appended to disk"
            }
        }
    }
}
