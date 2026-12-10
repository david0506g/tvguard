import Foundation
import CryptoKit

/// `--self-test` mode: validates the bundled adb and prints its identity
/// without opening the UI. Used by build-macos.sh and CI smoke checks.
enum SelfTest {
    static func run() {
        var ok = true
        print("bundle=\(Bundle.main.bundlePath)")

        let runtime = Bundle.main.resourceURL?.appendingPathComponent("runtime")
        let adb = runtime?.appendingPathComponent("adb/adb")
        let fileManager = FileManager.default

        if let adb, fileManager.isExecutableFile(atPath: adb.path) {
            print("adb=OK path=\(adb.path)")
            let process = Process()
            process.executableURL = adb
            process.arguments = ["version"]
            let pipe = Pipe()
            process.standardOutput = pipe
            process.standardError = pipe
            do {
                try process.run()
                process.waitUntilExit()
                let data = pipe.fileHandleForReading.readDataToEndOfFile()
                let output = String(decoding: data, as: UTF8.self)
                let firstLine = output.split(separator: "\n").first.map(String.init) ?? ""
                print("adb_client=\(firstLine)")
            } catch {
                print("adb_run=FAILED \(error.localizedDescription)")
                ok = false
            }
        } else {
            print("adb=MISSING")
            ok = false
        }

        print(ok ? "SELFTEST OK" : "SELFTEST FAILED")
    }
}
