# GlassRec

Perekam layar Android bertema liquid glass dengan ikon hitam.

## Fitur
- Rekam layar H.264 + AAC ke `Movies/GlassRec` (MediaStore, tanpa izin penyimpanan)
- **Suara aplikasi** (AudioPlaybackCapture, Android 10+): merekam audio yang diputar HP, bukan suara pengguna
- Pilihan sumber suara: tanpa suara, aplikasi, mikrofon, atau aplikasi + mikrofon
- Jeda/lanjut, bisukan mikrofon saat merekam
- Panel kontrol melayang (bisa digeser) dan notifikasi dengan tombol Jeda/Stop
- Facecam: bulatan kamera depan yang melayang
- Pengaturan resolusi (100/75/50%), FPS (24/30/60), bitrate (4/8/16 Mbps)
- Daftar rekaman: putar, bagikan, hapus

## Build
1. Buka folder ini di Android Studio (Ladybug atau lebih baru), tunggu sinkronisasi Gradle.
2. Run di perangkat Android 10+ (minSdk 29), atau `./gradlew assembleDebug`.
   APK ada di `app/build/outputs/apk/debug/app-debug.apk`.

## Catatan
- Aplikasi yang menolak ditangkap audionya (mis. sebagian aplikasi DRM/streaming berbayar, panggilan telepon) akan terekam tanpa suara.
- Panel kontrol dan facecam ikut terlihat di rekaman karena melayang di atas layar.
