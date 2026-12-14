# Ukuran unduhan pembaruan MusikKu

MusikKu tetap menerbitkan APK lengkap untuk setiap versi. APK penuh diperlukan sebagai jalur cadangan dan sebagai file akhir yang dipasang Android. Untuk perangkat yang memenuhi syarat, updater dapat mengunduh patch delta yang lebih kecil lalu menyusun kembali APK lengkap di penyimpanan privat aplikasi.

## 1. Pembaruan delta APK

Saat GitHub Actions membuat rilis baru, workflow membandingkan APK rilis tersebut dengan APK rilis stabil sebelumnya untuk setiap ABI:

- `arm64-v8a`
- `armeabi-v7a`
- `x86_64`
- `universal`

Workflow membuat patch BSDIFF40, menjalankan `bspatch`, lalu membandingkan hasil rekonstruksi dengan APK target byte-per-byte. Patch hanya disertakan apabila ukurannya setidaknya 10% lebih kecil daripada APK penuh. Rilis juga memuat `MusikKu-delta-index.json`, yang mencatat versi dasar, ABI, ukuran, serta SHA-256 APK lama dan baru.

Updater hanya menggunakan delta untuk paket produksi `id.musikku.player`, versi dasar yang persis sama, dan ABI yang cocok. Sebelum patch dipakai, updater memverifikasi hash dan ukuran APK yang sedang terpasang serta hash patch dari metadata aset GitHub. Setelah rekonstruksi, hash dan ukuran APK lengkap harus cocok dengan aset APK rilis. Android kemudian memasang APK lengkap tersebut seperti pembaruan biasa.

Apabila pengguna melewati versi, APK lama tidak cocok byte-per-byte, patch tidak tersedia, patch terlalu besar, atau salah satu verifikasi gagal, updater kembali mengunduh APK penuh. Pengguna tidak akan terkunci hanya karena delta tidak tersedia. Build Dev juga tetap memakai APK penuh.

## 2. APK penuh dan ABI

Empat APK penuh tetap menjadi aset utama setiap rilis:

- `MusikKu-arm64-v8a.apk` untuk mayoritas ponsel Android 64-bit.
- `MusikKu-armeabi-v7a.apk` untuk perangkat ARM 32-bit.
- `MusikKu-x86_64.apk` untuk perangkat x86_64.
- `MusikKu-universal.apk` sebagai fallback kompatibilitas.

APK tidak disimpan di Git repository; GitHub Actions menerbitkannya sebagai GitHub Release asset. Updater memilih APK sesuai ABI perangkat, lalu memakai universal jika tidak ada kecocokan.

## 3. Unduhan terputus dan penyimpanan

Unduhan APK penuh yang terputus dapat dilanjutkan melalui HTTP Range. Unduhan delta saat ini dimulai ulang ketika terputus; apabila patch gagal atau basisnya tidak cocok, updater memakai unduhan APK penuh yang dapat dilanjutkan.

File patch dan APK hasil rekonstruksi hanya sementara di penyimpanan privat aplikasi. Setelah berhasil disiapkan, patch dibersihkan dan hanya APK lengkap yang menunggu pemasangan. APK tidak dipasang sebagai aplikasi kedua. Application ID dan kunci tanda tangan produksi tetap harus dipertahankan agar Android memperbarui instalasi yang sama dan menjaga data aplikasi.

## 4. Ukuran repository Git

Ukuran unduhan pengguna berbeda dari ukuran repository saat developer melakukan `git push`. Folder `.gradle`, `build`, `.dart_tool`, `ephemeral`, `.idea`, APK, AAB, IPA, dan ZIP hasil build tidak perlu di-commit.

Periksa ukuran objek Git lokal dengan:

```powershell
git count-objects -vH
```

Aturan `.gitignore` mencegah file baru ikut di-stage, tetapi tidak otomatis mengeluarkan artefak yang sudah pernah di-commit. Sebelum membersihkan riwayat, buat backup dan koordinasikan perubahan karena penulisan ulang riwayat mengubah commit ID.
