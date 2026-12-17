import SwiftUI

@main
struct ComfyUIRemoteApp: App {
    @State private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(model)
        }
    }
}

/// A short message that slides up from the bottom and disappears on its own.
struct ToastModifier: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let text = model.message {
                    Text(text)
                        .font(.callout)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.thinMaterial, in: Capsule())
                        .padding(.horizontal)
                        .padding(.bottom, 24)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .onTapGesture { model.message = nil }
                }
            }
            .animation(.default, value: model.message)
            .task(id: model.message) {
                guard model.message != nil else { return }
                try? await Task.sleep(for: .seconds(3))
                if !Task.isCancelled { model.message = nil }
            }
    }
}

extension View {
    func toast() -> some View { modifier(ToastModifier()) }
}
