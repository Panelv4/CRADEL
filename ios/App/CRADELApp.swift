import SwiftUI
import CRADELProtocol

@main
struct CRADELApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var settings: SettingsStore
    @StateObject private var session: SessionModel

    init() {
        let s = SettingsStore()
        _settings = StateObject(wrappedValue: s)
        _session = StateObject(wrappedValue: SessionModel(settings: s))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(settings)
                .environmentObject(session)
        }
    }
}

struct RootView: View {
    var body: some View {
        TabView {
            ChatView()
                .tabItem { Label("Chat", systemImage: "bubble.left.and.bubble.right") }
            RunView()
                .tabItem { Label("Run", systemImage: "list.bullet.rectangle") }
            VisualWorkspace()
                .tabItem { Label("Visual", systemImage: "viewfinder") }
            SettingsView()
                .tabItem { Label("Settings", systemImage: "gearshape") }
        }
    }
}
