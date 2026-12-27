# Soniva

Android 4.0（API 14）以降で動作する、軽量・高カスタマイズな音楽クライアントアプリです。

## 主な機能

- **マルチソース対応**: YouTube Music・SoundCloud・ローカル音楽の統合再生／モード切替、複数アカウントおよび YouTube ブランドチャンネル切替
- **外観とテーマ**: アプリ全体 4 テーマ（`Material` / `Solid` / `Graphite` / `Everything`）、再生画面のジャケット／コントロール個別カスタム、フローティングタブ（ライブブラー対応）、ホーム画面の並べ替え・季節装飾、オーディオスペクトラム、アプリアイコン変更
- **音質エンジン・再生機能**: DSEE 高域補完、プリセット＆カスタム保存対応イコライザー、クロスフェード／BPM リアルタイム表示、Discord リッチプレゼンス連携
- **歌詞・ウィジェット**: 同期／非同期歌詞およびローカル `.lrc` / `.txt` 読み込み、テーマ連動ホームウィジェット（2×2 / 4×1 / 4×2）
- **アプリ内更新確認**: 「Soniva について」から GitHub Releases の最新バージョンを確認・インストール可能（[FORM Versioning System](https://github.com/SuperZero1288/Soniva/releases) 準拠）

## ビルド方法

- **開発ビルド（デバッグ署名）**
  ```powershell
  .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
  ```
- **配布ビルド（ピン留め済みリリース署名）**
  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\build-soniva-release.ps1
  ```
  配布用 PKCS12 キーストア（`%USERPROFILE%\.android\soniva-release\soniva-release.p12`）および証明書 SHA-256 の検証を通過した場合のみ署名付きリリース APK を生成します。

## ライセンス・商標について

YouTube Music は Google LLC の商標です。Soniva は独立した非公式クライアントです。
