import Cocoa
import FlutterMacOS

class MainFlutterWindow: NSWindow {
  override func awakeFromNib() {
    let flutterViewController = FlutterViewController()
    self.contentViewController = flutterViewController
    self.setContentSize(NSSize(width: 1360, height: 840))
    self.minSize = NSSize(width: 460, height: 560)
    self.title = "Soniva"
    self.titleVisibility = .hidden
    self.titlebarAppearsTransparent = true
    self.styleMask.insert(.fullSizeContentView)
    self.center()

    RegisterGeneratedPlugins(registry: flutterViewController)

    let channel = FlutterMethodChannel(
      name: "soniva/window",
      binaryMessenger: flutterViewController.engine.binaryMessenger
    )
    channel.setMethodCallHandler { [weak self] call, result in
      guard let win = self else { result(nil); return }
      switch call.method {
      case "startDrag":
        if let event = NSApp.currentEvent { win.performDrag(with: event) }
        result(nil)
      case "minimize":
        win.miniaturize(nil)
        result(nil)
      case "toggleMaximize":
        win.zoom(nil)
        result(nil)
      case "close":
        win.close()
        result(nil)
      case "setTitle":
        if let t = call.arguments as? String { win.title = t }
        result(nil)
      case "setWmManaged", "setDark":
        result(nil)
      case "pickFolder", "pickFile":
        let panel = NSOpenPanel()
        let isFolder = call.method == "pickFolder"
        panel.canChooseDirectories = isFolder
        panel.canChooseFiles = !isFolder
        panel.allowsMultipleSelection = false
        panel.beginSheetModal(for: win) { resp in
          result(resp == .OK ? panel.url?.path : nil)
        }
      default:
        result(FlutterMethodNotImplemented)
      }
    }

    super.awakeFromNib()
  }
}
