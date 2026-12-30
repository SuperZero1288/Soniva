import Cocoa
import FlutterMacOS

class MainFlutterWindow: NSWindow, NSWindowDelegate {
  private var windowChannel: FlutterMethodChannel?
  private var confirmClose = false
  private var forceClosing = false

  override func awakeFromNib() {
    self.delegate = self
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
    self.windowChannel = channel
    channel.setMethodCallHandler { [weak self] call, result in
      guard let win = self else { result(nil); return }
      switch call.method {
      case "startDrag":
        result(nil)
        if let event = NSApp.currentEvent { win.performDrag(with: event) }
      case "minimize":
        win.miniaturize(nil)
        result(nil)
      case "toggleMaximize":
        win.zoom(nil)
        result(nil)
      case "close":
        win.forceClosing = true
        win.close()
        result(nil)
      case "setConfirmClose":
        if let confirm = call.arguments as? Bool {
          win.confirmClose = confirm
        }
        result(nil)
      case "setTitle":
        if let t = call.arguments as? String { win.title = t }
        result(nil)
      case "setDark":
        if let dark = call.arguments as? Bool {
          win.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
        }
        result(nil)
      case "setWmManaged":
        result(nil)
      case "pickFolder", "pickFile":
        let panel = NSOpenPanel()
        let isFolder = call.method == "pickFolder"
        panel.canChooseDirectories = isFolder
        panel.canChooseFiles = !isFolder
        panel.allowsMultipleSelection = false
        if let args = call.arguments as? [String: Any] {
          if let t = args["title"] as? String { panel.title = t }
          if !isFolder, let exts = args["extensions"] as? [String], !exts.isEmpty {
            panel.allowedFileTypes = exts
          }
        }
        panel.beginSheetModal(for: win) { resp in
          result(resp == .OK ? panel.url?.path : nil)
        }
      default:
        result(FlutterMethodNotImplemented)
      }
    }

    super.awakeFromNib()
  }

  func windowShouldClose(_ sender: NSWindow) -> Bool {
    if confirmClose && !forceClosing {
      windowChannel?.invokeMethod("closeRequested", arguments: nil)
      return false
    }
    return true
  }
}
