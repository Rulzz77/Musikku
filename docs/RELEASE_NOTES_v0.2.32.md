# MusikKu v0.2.32

## Yang baru

- Memperbaiki halaman **Baru Diputar** agar lagu lama yang belum memiliki rincian harian tetap muncul berdasarkan tanggal terakhir diputar yang tersimpan.
- Memisahkan tanggal riwayat lama dari statistik harian: jumlah pemutaran dan durasi seumur hidup tidak dihitung ulang seolah-olah terjadi pada satu hari.
- Menambahkan keterangan pada entri lama yang hanya memiliki tanggal terakhir diputar.
- Menyederhanakan Library dengan menghapus rak Smart Playlist dan kartu Most Played, Recently Played, Most Listened, serta Forgotten Tracks dari bagian bawah Library.
- Mempertahankan halaman Baru Diputar, pintasan riwayat, dan Replay.
- Memperbarui GitHub Action `peter-evans/create-pull-request` ke versi v8 untuk otomasi pemeriksaan upstream Spicy Lyrics.

## Catatan

Aturan Smart Playlist yang tersimpan tidak dihapus; hanya tampilan raknya yang dilepas dari Library. Data statistik mendengarkan tidak ditulis ulang. Riwayat lama yang tidak memiliki data harian hanya dapat menampilkan tanggal terakhir diputar, bukan merekonstruksi setiap tanggal pemutaran.
