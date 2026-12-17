import Foundation

struct Server: Codable, Identifiable, Hashable {
    var id: String
    var name: String
    var url: String

    var displayName: String { name.isEmpty ? url : name }
}

/// The server being added or edited in the editor sheet.
struct ServerDraft: Identifiable {
    let id: String
    var name: String
    var url: String
    let isNew: Bool
}

struct ComfyError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// Stored settings (UserDefaults).
final class Prefs {
    private let d = UserDefaults.standard

    var servers: [Server] {
        get {
            guard let data = d.data(forKey: "servers") else { return [] }
            return (try? JSONDecoder().decode([Server].self, from: data)) ?? []
        }
        set { d.set(try? JSONEncoder().encode(newValue), forKey: "servers") }
    }

    var selectedServerId: String? {
        get { d.string(forKey: "selectedServer") }
        set { d.set(newValue, forKey: "selectedServer") }
    }

    var workflowJSON: Data? {
        get { d.data(forKey: "workflowJSON") }
        set { d.set(newValue, forKey: "workflowJSON") }
    }

    var workflowName: String? {
        get { d.string(forKey: "workflowName") }
        set { d.set(newValue, forKey: "workflowName") }
    }

    /// nil = use the default node; "" = explicitly none.
    var imageNodeId: String? {
        get { d.string(forKey: "imageNode") }
        set { d.set(newValue, forKey: "imageNode") }
    }

    /// nil = use the default node; "" = explicitly none.
    var promptNodeId: String? {
        get { d.string(forKey: "promptNode") }
        set { d.set(newValue, forKey: "promptNode") }
    }

    var randomizeSeed: Bool {
        get { d.object(forKey: "randomizeSeed") as? Bool ?? true }
        set { d.set(newValue, forKey: "randomizeSeed") }
    }

    var lastPrompt: String {
        get { d.string(forKey: "lastPrompt") ?? "" }
        set { d.set(newValue, forKey: "lastPrompt") }
    }
}
