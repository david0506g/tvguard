import AppKit

if CommandLine.arguments.contains("--self-test") {
    SelfTest.run()
    exit(0)
}

let application = NSApplication.shared
let delegate = AppDelegate()
application.delegate = delegate
application.setActivationPolicy(.regular)
application.run()
