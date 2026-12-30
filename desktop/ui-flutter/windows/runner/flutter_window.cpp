#include "flutter_window.h"

#include <flutter/standard_method_codec.h>

#include <optional>
#include <string>
#include <vector>

#include "flutter/generated_plugin_registrant.h"

namespace {

std::wstring Utf8ToWide(const std::string& s) {
  if (s.empty()) return {};
  int needed = MultiByteToWideChar(CP_UTF8, 0, s.c_str(),
                                   static_cast<int>(s.size()), nullptr, 0);
  if (needed <= 0) return {};
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.c_str(), static_cast<int>(s.size()),
                      out.data(), needed);
  return out;
}

}  // namespace

FlutterWindow::FlutterWindow(const flutter::DartProject& project)
    : project_(project) {}

FlutterWindow::~FlutterWindow() {}

bool FlutterWindow::OnCreate() {
  if (!Win32Window::OnCreate()) {
    return false;
  }

  RECT frame = GetClientArea();
  flutter_controller_ = std::make_unique<flutter::FlutterViewController>(
      frame.right - frame.left, frame.bottom - frame.top, project_);
  if (!flutter_controller_->engine() || !flutter_controller_->view()) {
    return false;
  }
  RegisterPlugins(flutter_controller_->engine());

  window_channel_ =
      std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
          flutter_controller_->engine()->messenger(), "soniva/window",
          &flutter::StandardMethodCodec::GetInstance());

  window_channel_->SetMethodCallHandler(
      [this](
          const flutter::MethodCall<flutter::EncodableValue>& call,
          std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>>
              result) {
        const auto& method = call.method_name();
        if (method == "startDrag") {
          result->Success();
          StartWindowDrag();
        } else if (method == "minimize") {
          MinimizeWindow();
          result->Success();
        } else if (method == "toggleMaximize") {
          ToggleMaximize();
          result->Success();
        } else if (method == "close") {
          force_closing_ = true;
          if (GetHandle()) {
            PostMessageW(GetHandle(), WM_CLOSE, 0, 0);
          }
          result->Success();
        } else if (method == "setConfirmClose") {
          bool confirm = false;
          if (const auto* b = std::get_if<bool>(call.arguments())) {
            confirm = *b;
          }
          confirm_close_ = confirm;
          result->Success();
        } else if (method == "setWmManaged") {
          bool managed = false;
          if (const auto* b = std::get_if<bool>(call.arguments())) {
            managed = *b;
          }
          SetWmManaged(managed);
          result->Success();
        } else if (method == "setDark") {
          bool dark = true;
          if (const auto* b = std::get_if<bool>(call.arguments())) {
            dark = *b;
          }
          SetDarkTitle(dark);
          result->Success();
        } else if (method == "setTitle") {
          if (const auto* s = std::get_if<std::string>(call.arguments())) {
            SetWindowTitle(Utf8ToWide(*s));
          }
          result->Success();
        } else if (method == "pickFolder" || method == "pickFile") {
          bool is_folder = (method == "pickFolder");
          std::wstring title = is_folder ? L"Select Folder" : L"Select File";
          std::vector<std::wstring> exts;
          if (const auto* m =
                  std::get_if<flutter::EncodableMap>(call.arguments())) {
            auto it_t = m->find(flutter::EncodableValue("title"));
            if (it_t != m->end()) {
              if (const auto* ts = std::get_if<std::string>(&it_t->second)) {
                title = Utf8ToWide(*ts);
              }
            }
            auto it_e = m->find(flutter::EncodableValue("extensions"));
            if (it_e != m->end()) {
              if (const auto* lst =
                      std::get_if<flutter::EncodableList>(&it_e->second)) {
                for (const auto& v : *lst) {
                  if (const auto* es = std::get_if<std::string>(&v)) {
                    exts.push_back(Utf8ToWide(*es));
                  }
                }
              }
            }
          }
          auto picked = PickFileOrFolder(is_folder, title, exts);
          if (picked.has_value()) {
            result->Success(flutter::EncodableValue(*picked));
          } else {
            result->Success(flutter::EncodableValue());
          }
        } else {
          result->NotImplemented();
        }
      });

  SetChildContent(flutter_controller_->view()->GetNativeWindow());

  flutter_controller_->engine()->SetNextFrameCallback([&]() {
    this->Show();
  });
  flutter_controller_->ForceRedraw();

  return true;
}

void FlutterWindow::OnDestroy() {
  window_channel_.reset();
  if (flutter_controller_) {
    flutter_controller_ = nullptr;
  }
  Win32Window::OnDestroy();
}

LRESULT
FlutterWindow::MessageHandler(HWND hwnd, UINT const message,
                              WPARAM const wparam,
                              LPARAM const lparam) noexcept {
  // Intercept OS close requests (Alt+F4 / taskbar close) when playback close confirmation is enabled.
  if (message == WM_CLOSE && confirm_close_ && !force_closing_ &&
      window_channel_) {
    window_channel_->InvokeMethod("closeRequested", nullptr);
    return 0;
  }

  // Forward mouse Back/Forward side buttons (XBUTTON1/2) & browser keys directly to Dart.
  if (message == WM_XBUTTONUP && window_channel_) {
    const WORD btn = GET_XBUTTON_WPARAM(wparam);
    if (btn == XBUTTON1) {
      window_channel_->InvokeMethod("navBack", nullptr);
      return TRUE;
    }
    if (btn == XBUTTON2) {
      window_channel_->InvokeMethod("navForward", nullptr);
      return TRUE;
    }
  } else if (message == WM_APPCOMMAND && window_channel_) {
    const UINT cmd = GET_APPCOMMAND_LPARAM(lparam);
    if (cmd == APPCOMMAND_BROWSER_BACKWARD) {
      window_channel_->InvokeMethod("navBack", nullptr);
      return TRUE;
    }
    if (cmd == APPCOMMAND_BROWSER_FORWARD) {
      window_channel_->InvokeMethod("navForward", nullptr);
      return TRUE;
    }
  }

  // Apply edge/corner resize cursors before Flutter's cursor handler resets them to IDC_ARROW.
  if (message == WM_SETCURSOR) {
    const WPARAM hit = static_cast<WPARAM>(LOWORD(lparam));
    if (hit == HTLEFT || hit == HTRIGHT || hit == HTTOP || hit == HTBOTTOM ||
        hit == HTTOPLEFT || hit == HTTOPRIGHT || hit == HTBOTTOMLEFT ||
        hit == HTBOTTOMRIGHT) {
      return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
    }
  }

  if (flutter_controller_) {
    std::optional<LRESULT> result =
        flutter_controller_->HandleTopLevelWindowProc(hwnd, message, wparam,
                                                      lparam);
    if (result) {
      return *result;
    }
  }

  switch (message) {
    case WM_FONTCHANGE:
      if (flutter_controller_ && flutter_controller_->engine()) {
        flutter_controller_->engine()->ReloadSystemFonts();
      }
      break;
  }

  return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
}
