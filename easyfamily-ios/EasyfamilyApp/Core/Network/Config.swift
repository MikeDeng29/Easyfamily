import Foundation

enum Config {
    #if DEBUG
    /// Override with the launch argument `-apiBaseURL http://localhost:8080` for a local backend.
    static let apiBaseURL = UserDefaults.standard.string(forKey: "apiBaseURL") ?? "https://easyfamily.xin"
    #else
    static let apiBaseURL = "https://easyfamily.xin"
    #endif
}
