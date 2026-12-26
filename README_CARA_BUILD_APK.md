# Cara Build ModBoost menjadi File APK

Proyek ini adalah kerangka **Android Studio (Kotlin + Shizuku + WebView)** yang sudah memuat antarmuka terbaru `modboost_app.html` (termasuk mode Normal/Seimbang/Fokus Game, install modul file, mode Landscape, Game Space, dan kerangka *OverlayService*).

## Opsi 1: Menggunakan Android Studio (PC/Laptop)
1. Ekstrak folder `ModBoostAndroid` dari file ZIP ini.
2. Buka **Android Studio** → pilih **Open** → arahkan ke folder `ModBoostAndroid`.
3. Tunggu proses *Gradle Sync* selesai (membutuhkan koneksi internet pertama kali untuk mengunduh library Android & Shizuku).
4. Klik menu **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
5. File `.apk` siap dipasang akan berada di `app/build/outputs/apk/debug/app-debug.apk`.

## Opsi 2: Build Otomatis lewat GitHub Actions (Bisa dari HP!)
1. Buat repository baru di GitHub dan unggah seluruh isi folder `ModBoostAndroid` (termasuk folder `.github/workflows/build-apk.yml`).
2. Buka tab **Actions** di repository GitHub kamu.
3. Jalankan workflow **Build ModBoost Debug APK**.
4. Setelah selesai, unduh file **ModBoost-debug-apk** di bagian *Artifacts*.

## Catatan Penggunaan
- Untuk menguji `OverlayService` (handle merah di sisi kiri layar saat membuka game lain), izinkan **Display over other apps** di pengaturan Android.
- Untuk menjalankan perintah modul sistem (seperti `cmd game mode performance` dan `am kill-all`) secara non-root di perangkat asli, pastikan aplikasi **Shizuku** sudah aktif dan diberi izin.
