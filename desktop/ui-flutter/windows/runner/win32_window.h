#ifndef RUNNER_WIN32_WINDOW_H_
#define RUNNER_WIN32_WINDOW_H_

#include <windows.h>

#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <vector>

class Win32Window {
 public:
  struct Point {
    unsigned int x;
    unsigned int y;
    Point(unsigned int x, unsigned int y) : x(x), y(y) {}
  };

  struct Size {
    unsigned int width;
    unsigned int height;
    Size(unsigned int width, unsigned int height)
        : width(width), height(height) {}
  };

  Win32Window();
  virtual ~Win32Window();

  bool Create(const std::wstring& title, const Point& origin, const Size& size);
  bool Show();
  void Destroy();
  void SetChildContent(HWND content);
  HWND GetHandle();
  void SetQuitOnClose(bool quit_on_close);
  RECT GetClientArea();

  // Soniva native Win32 chrome & WM-exemption helpers
  void StartWindowDrag();
  void MinimizeWindow();
  void ToggleMaximize();
  void SetWmManaged(bool managed);
  void SetDarkTitle(bool dark);
  void SetWindowTitle(const std::wstring& title);
  std::optional<std::string> PickFileOrFolder(
      bool folder,
      const std::wstring& dialog_title,
      const std::vector<std::wstring>& extensions);

 protected:
  virtual LRESULT MessageHandler(HWND window,
                                 UINT const message,
                                 WPARAM const wparam,
                                 LPARAM const lparam) noexcept;
  virtual bool OnCreate();
  virtual void OnDestroy();

 private:
  friend class WindowClassRegistrar;

  static LRESULT CALLBACK WndProc(HWND const window,
                                  UINT const message,
                                  WPARAM const wparam,
                                  LPARAM const lparam) noexcept;
  static LRESULT CALLBACK ChildSubclassProc(HWND const child,
                                            UINT const message,
                                            WPARAM const wparam,
                                            LPARAM const lparam) noexcept;
  static Win32Window* GetThisFromHandle(HWND const window) noexcept;
  static void ApplyDwm(HWND const window, bool dark, bool rounded);
  static RECT MonitorWorkArea(HWND const window);
  static double DpiScale(HWND const window);
  LRESULT HitTestResizeBorder(HWND const hwnd, int screen_x, int screen_y) const;
  HWND EnsureOwnerWindow();
  void EnsureWmExemptLocked();
  void ApplyWmModeStyles(bool show_toggle);

  bool quit_on_close_ = false;
  bool wm_managed_ = false;
  bool custom_maximized_ = false;
  bool dark_mode_ = true;
  bool shown_once_ = false;
  bool has_saved_rect_ = false;
  RECT saved_restore_rect_{};

  // Native mouse-capture border resize state (works without WS_THICKFRAME so WMs never hook us!)
  bool resizing_ = false;
  bool has_pending_resize_ = false;
  bool in_wm_lock_ = false;
  WPARAM resize_hit_ = HTNOWHERE;
  POINT resize_start_pt_{};
  RECT resize_start_rect_{};
  RECT pending_resize_rect_{};
  WNDPROC orig_child_wndproc_ = nullptr;
  void FlushPendingResize(HWND hwnd);

  HWND window_handle_ = nullptr;
  HWND owner_handle_ = nullptr;
  HWND child_content_ = nullptr;
};

#endif  // RUNNER_WIN32_WINDOW_H_
