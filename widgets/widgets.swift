// Captura SOLO los widgets del escritorio y los escribe como JSON en stdout.
// No guarda archivos ni captura otras ventanas o la pantalla completa.
import CoreGraphics
import Foundation
import ImageIO
import ScreenCaptureKit
import UniformTypeIdentifiers

// Solo comprueba el permiso: nunca lo solicita por su cuenta.
guard CGPreflightScreenCaptureAccess() else {
    print(#"{"error":"permiso","widgets":[]}"#)
    exit(0)
}
_ = CGMainDisplayID()      // inicia la conexion con el servidor de ventanas

let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
// Los widgets son ventanas del Centro de notificaciones al nivel del escritorio.
let windows = content.windows.filter {
    $0.owningApplication?.bundleIdentifier == "com.apple.notificationcenterui"
        && $0.windowLayer < 0 && $0.frame.width >= 100 && $0.frame.height >= 100
        && $0.frame.width <= 800 && $0.frame.height <= 800
}.sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }

var widgets: [[String: Any]] = []
for window in windows {
    let config = SCStreamConfiguration()
    config.width = Int(window.frame.width * 2)
    config.height = Int(window.frame.height * 2)
    config.showsCursor = false
    config.ignoreShadowsSingleWindow = true
    let filter = SCContentFilter(desktopIndependentWindow: window)
    let shot: CGImage? = await withCheckedContinuation { done in
        SCScreenshotManager.captureImage(contentFilter: filter, configuration: config) { image, _ in
            done.resume(returning: image)
        }
    }
    guard let image = shot else { continue }
    let data = NSMutableData()
    guard let png = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil)
    else { continue }
    CGImageDestinationAddImage(png, image, nil)
    guard CGImageDestinationFinalize(png) else { continue }
    widgets.append(["id": Int(window.windowID), "w": window.frame.width, "h": window.frame.height,
                    "png": (data as Data).base64EncodedString()])
}
FileHandle.standardOutput.write(try JSONSerialization.data(withJSONObject: ["widgets": widgets]))
