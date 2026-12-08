import SwiftUI
import CRADELProtocol
import CRADELAdapter

struct RunView: View {
    @EnvironmentObject var session: SessionModel
    @State private var showBrowser = false

    var body: some View {
        VStack(spacing: 0) {
            header
            Divider()
            if session.steps.isEmpty {
                emptyState
            } else {
                stepList
            }
        }
        .navigationTitle("Run")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { showBrowser = true } label: {
                    Image(systemName: "safari")
                }
            }
        }
        .sheet(isPresented: $showBrowser) { BrowserSheet() }
        .confirmationDialog(
            "Approve this action?",
            isPresented: Binding(get: { session.pendingApproval != nil },
                                 set: { if !$0 { session.resolveApproval(false) } }),
            titleVisibility: .visible
        ) {
            Button("Approve") { session.resolveApproval(true) }
            Button("Deny", role: .destructive) { session.resolveApproval(false) }
        } message: {
            if let p = session.pendingApproval {
                Text("[\(p.risk.label)] \(p.actionDescription)\n\n\(p.reason)\n\nNo answer defaults to DENY.")
            }
        }
    }

    private var header: some View {
        HStack {
            StatusChip(status: session.runStatus)
            Spacer()
            if let outcome = session.runOutcome {
                Text(outcome)
                    .font(.caption)
                    .lineLimit(2)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.trailing)
            }
            Button(role: .destructive) {
                session.stopRun()
            } label: {
                Label("STOP", systemImage: "stop.circle.fill")
                    .font(.subheadline.bold())
            }
            .disabled(!session.isBusy)
        }
        .padding(10)
    }

    private var emptyState: some View {
        VStack(spacing: 10) {
            Image(systemName: "list.bullet.rectangle.portrait")
                .font(.largeTitle)
                .foregroundStyle(.secondary)
            Text("No steps yet")
                .foregroundStyle(.secondary)
            Text("Start a run from the Chat tab with \"task: …\". Each proposed action appears here with its approval and verification state.")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 30)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var stepList: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                ForEach(session.steps, id: \.index) { step in
                    StepRow(step: step)
                }
            }
            .padding()
        }
    }
}

struct StatusChip: View {
    let status: RunStatus

    var body: some View {
        Text(status.rawValue.uppercased())
            .font(.caption2.bold())
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(color.opacity(0.2))
            .clipShape(Capsule())
    }

    private var color: Color {
        switch status {
        case .idle: return .gray
        case .running, .awaitingModel, .acting, .awaitingApproval, .recovering:
            return .blue
        case .done: return .green
        case .failed, .timedOut: return .red
        case .stopped, .interrupted: return .orange
        case .unverified: return .purple
        case .awaitingInput: return .teal
        }
    }
}

/// Six-state chip: proposed / approved / executed / verified are visibly distinct —
/// a step that stops at "proposed" can never be mistaken for a completed action.
struct StepRow: View {
    let step: StepRecord

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text("#\(step.index + 1)")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                Text(step.actionName)
                    .font(.subheadline.bold())
                Spacer()
                if step.attemptRetries > 0 {
                    Text("retry×\(step.attemptRetries)")
                        .font(.caption2)
                        .foregroundStyle(.orange)
                }
            }
            if let thought = step.thought, !thought.isEmpty {
                Text(thought)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .italic()
            }
            HStack(spacing: 4) {
                StateTag(label: "observed", active: true, color: .gray)
                StateTag(label: "proposed", active: true, color: .blue)
                if let approval = step.approval {
                    StateTag(label: approval == "granted" ? "approved" : "denied",
                             active: true,
                             color: approval == "granted" ? .green : .red)
                }
                StateTag(label: "executed", active: step.executed, color: .indigo)
                if let settled = step.settled {
                    StateTag(label: settled ? "settled" : "unsettled", active: true,
                             color: settled ? .teal : .orange)
                }
                if let verified = step.verified {
                    StateTag(label: verified ? "verified" : "no change",
                             active: true,
                             color: verified ? .green : .orange)
                }
            }
            Text(step.result)
                .font(.caption)
                .foregroundStyle(.primary)
                .textSelection(.enabled)
            if !step.policyDecision.isEmpty {
                Text("policy: \(step.policyDecision)")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(10)
        .background(Color(.secondarySystemBackground))
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }
}

struct StateTag: View {
    let label: String
    let active: Bool
    let color: Color

    var body: some View {
        Text(label)
            .font(.caption2.weight(.semibold))
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .foregroundStyle(active ? color : Color.secondary.opacity(0.4))
            .background((active ? color : Color.gray).opacity(0.15))
            .clipShape(Capsule())
            .opacity(active ? 1 : 0.5)
    }
}
