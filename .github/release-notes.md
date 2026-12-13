## Miyorare v1.4.31

Try 11 looks for Manga Details, lock the reader controls while you scroll and filter Feed by unread notifications. This update also protects existing books during import and checks backup files before cleanup.

### ✨ What's New

- **11 Manga Details styles** — Preview a style on the manga you’re viewing or browse the gallery in Appearance. Your choice applies to manga in the Normal library. Private titles and novels keep Classic.
- **Touch lock** — Lock the controls while reading manga or EPUB books. You can still swipe or scroll. Tap the screen to reveal the unlock button.
- **Explore extension sources** — Check available languages and preview listed websites before installing. For installed extensions, search for individual sources, change their settings or switch them on and off.
- **Unread notifications** — Turn on Unread in Feed to see only pending notifications. Turn it off to see the full list again.
- **Navigation bar background** — Preview a solid or transparent background for the navigation bar in Appearance.

### 🚀 Improvements

- **More control over Sets** — Collapse the Set selector to make room for covers. Creating a Set no longer switches your active Set. Choose Set as active when you’re ready to switch.
- **Clearer chapter lists** — Details tells you when it’s showing a downloaded copy after a source fails. You can distinguish chapters that are still loading from a list with no matches for your search or filters.
- **Why a download is waiting** — Check whether a download is waiting for Wi-Fi or a free slot. Download settings explain how many titles and pages can load at once and warn when Normal and Private folders overlap.
- **Find missing downloads** — Rescan from the Downloaded shelf if a title is missing. Downloads flags missing folders and explains why shared files or files with uncertain ownership were kept during removal.
- **More detail after a restore** — See warnings about missing sources, unsupported records and skipped reading sessions. When restoring statistics, you can include History if the backup contains it.
- **Search results that follow your choices** — Search checks that results still match the active search and source settings before showing them or opening a title. Valid results from other sources can stay available while one source refreshes.
- **Retry an empty chapter** — If you switch to a manga chapter that returns no pages, the current chapter stays open. Use Retry to load the intended chapter again.
- **Library filters** — When Hide library is active, you can turn it off from the results. Use Load more when filtering leaves too few items to scroll.
- **Category choices** — Check manga and novel counts for each category. Choosing a different Set in the favourites dialog leaves the active library Set in place.
- **Download storage** — Maintenance reports unrecorded files and checks for active or paused downloads before cleaning up old temporary files. New download folders use shorter names for unusually long titles.
- **Saving images** — Use the system file picker to save an image from the viewer. If a batch of pages stops saving, the message shows how many were saved and where the operation stopped.
- **Clearer errors** — Migration search distinguishes incomplete results from a search with no matches. Failed update checks offer a retry, and sources that cannot open sign-in explain why you cannot continue.
- **Manage all sources in an extension** — Enable or disable the sources of an installed extension together. The action includes sources hidden by the current search.
- **Local search** — Search rechecks which files belong in the Normal library when downloads and Private titles share storage. It also checks whether a local file is still available before opening it.

### 🐞 Fixes

- **Safer backup cleanup** — Scheduled cleanup checks a document’s identity and contents before deleting it. You’ll see a warning if older backups could not be removed or the folder could not be verified.
- **Protect existing local books** — An interrupted or invalid CBZ or ZIP import no longer replaces an existing book of the same name. Long file names keep their extensions during ZIP export.
- **Page turns in manga** — Right-to-left double-page reading advances one spread at a time with animations off. In a library group, a page turn now checks for more of a tall Webtoon image before changing chapters.
- **Bookmarks and reading progress** — Opening a bookmark in another chapter now follows the same reading progress rules even when the chapter has already loaded in the background.
- **Download only selected chapters** — Batch downloads respect your chapter selection and tell you when no chapters match.
- **Keep suggestions on connection errors** — If every source request fails, eligible suggestions stay on screen. A manual refresh lets you try again.
- **Extension catalogs** — Valid JSON catalogs now load even when they start with spaces, tabs or blank lines.
- **Undo in Favourites** — Undo restores the category memberships removed by that action and respects newer changes. Editing a group keeps its placements in hidden categories.
- **Novel translation** — Translation changes stay in the draft until saved. Switching to a different server origin requires a new API key. When selecting text, the reader explains how to leave out the translation.
- **Chapters sharing a spread** — In right-to-left double-page mode, opening the menu on a spread that spans two chapters keeps the slider and the saved position on the same chapter.
- **Feed selections** — Changing the Unread filter clears the old selection. Removing a batch of notifications gives you one Undo action for the batch.
- **Reading statistics** — Clearing reading sessions refreshes the yearly review across open statistics screens. The streak widget counts consecutive local calendar days across week boundaries.
- **Saved filters and shortcuts** — Distinct filter names no longer overwrite each other when their internal identifiers collide. A disabled History shortcut stays hidden after shortcuts refresh.
- **Source sessions** — Mihon extensions can use their own sign-in cookies without saved browser cookies overriding them. Blocking cookies from an unsuccessful ExHentai visit no longer interfere with later E-Hentai requests.
- **Tracker search** — Selecting a match or retrying a tracker search now uses the current query, even if an older search finishes later.
- **Private Favourites** — Returning within the 30-second grace period keeps the session open. If you cancel reauthentication, Private Favourites locks and explains what happened.
- **Custom covers** — A failed cover request can be retried on a later visit. Editing a custom cover now uses a separate copy of the image.
- **Reading pauses** — Time away from the reader no longer counts toward the current page timer. The reader releases a text-to-speech engine that fails to start.
- **Temporarily unavailable storage** — If storage is temporarily unavailable, a rescan keeps indexed downloads from that location.
- **Selection dialogs** — Tracker metadata choices remain visible alongside the instructions for choosing which fields to use.
- **Chapter search** — Resetting chapter filters now clears the search text as well.

<details>
<summary><strong>🇮🇩 Bahasa Indonesia</strong></summary>

Coba 11 gaya Detail Manga, kunci kontrol Reader saat menggulir, dan saring notifikasi yang belum dibaca di Feed. Pembaruan ini juga melindungi buku yang sudah ada saat impor dan memeriksa berkas cadangan sebelum pembersihan.

### ✨ Yang Baru

- **11 gaya Detail Manga** — Pratinjau gaya langsung pada manga yang sedang dibuka atau jelajahi galeri di Tampilan. Pilihan ini berlaku untuk manga di ruang Normal. Judul di ruang Private dan novel tetap memakai Classic.
- **Kunci sentuhan** — Kunci kontrol saat membaca manga atau buku EPUB. Kamu tetap bisa mengusap atau menggulir. Ketuk layar untuk menampilkan tombol buka kunci.
- **Jelajahi sumber ekstensi** — Periksa bahasa yang tersedia dan lihat pratinjau situs yang tercantum sebelum memasang ekstensi. Setelah terpasang, cari sumber tertentu, ubah pengaturannya, atau aktifkan dan nonaktifkan sumber.
- **Notifikasi belum dibaca** — Aktifkan filter Belum Dibaca di Feed untuk melihat notifikasi yang belum dibaca saja. Nonaktifkan filter untuk kembali ke daftar lengkap.
- **Latar bilah navigasi** — Lihat pratinjau latar solid atau transparan untuk bilah navigasi di Tampilan.

### 🚀 Peningkatan

- **Kontrol Set Favorit** — Ciutkan pemilih Set agar tersedia lebih banyak ruang untuk sampul. Membuat Set baru tidak lagi mengganti Set aktif. Pilih Jadikan aktif saat ingin beralih.
- **Daftar bab lebih jelas** — Detail memberi tahu ketika salinan unduhan ditampilkan karena sumber gagal dimuat. Kamu bisa membedakan bab yang masih dimuat dari daftar yang kosong karena pencarian atau filter.
- **Alasan unduhan mengantre** — Periksa apakah unduhan menunggu Wi-Fi atau giliran. Pengaturan unduhan menjelaskan jumlah judul dan halaman yang bisa diunduh bersamaan serta memperingatkan jika folder Normal dan Private bertumpang tindih.
- **Temukan unduhan yang hilang** — Pindai ulang dari rak Terunduh jika ada judul yang tidak muncul. Daftar Unduhan menandai folder yang hilang dan menjelaskan mengapa berkas bersama atau berkas yang belum jelas kepemilikannya dipertahankan saat penghapusan.
- **Laporan pemulihan lebih rinci** — Lihat peringatan tentang sumber yang hilang, catatan yang tidak didukung, dan sesi baca yang dilewati. Saat memulihkan statistik, kamu bisa menyertakan Riwayat jika tersedia di cadangan.
- **Hasil pencarian sesuai pilihan** — Pencarian memeriksa apakah hasil masih sesuai dengan pencarian dan pengaturan sumber yang aktif sebelum menampilkan hasil atau membuka judul. Hasil yang masih sesuai dari sumber lain dapat tetap tersedia saat satu sumber dimuat ulang.
- **Coba lagi saat bab kosong** — Jika bab manga tujuan tidak mengembalikan halaman, bab saat ini tetap terbuka. Pilih Coba Lagi untuk memuat ulang bab tujuan.
- **Filter pustaka** — Saat Sembunyikan pustaka aktif, kamu bisa menonaktifkannya dari hasil. Gunakan Muat lebih banyak jika hasil filter terlalu sedikit untuk digulir.
- **Pilihan kategori** — Periksa jumlah manga dan novel di setiap kategori. Memilih Set lain di dialog Favorit tidak mengganti Set yang aktif di pustaka.
- **Penyimpanan unduhan** — Pemeliharaan melaporkan berkas yang tidak tercatat dan memeriksa unduhan aktif atau dijeda sebelum membersihkan berkas sementara lama. Folder unduhan baru memakai nama lebih pendek untuk judul yang sangat panjang.
- **Menyimpan gambar** — Gunakan pemilih berkas sistem untuk menyimpan gambar dari penampil. Jika penyimpanan beberapa halaman terhenti, pesan menunjukkan jumlah halaman yang tersimpan dan posisi saat proses terhenti.
- **Pesan kesalahan lebih jelas** — Pencarian migrasi membedakan hasil yang belum lengkap dari pencarian tanpa kecocokan. Pemeriksaan pembaruan yang gagal bisa diulang. Jika proses masuk tidak tersedia, sumber memberi tahu mengapa kamu tidak bisa melanjutkan.
- **Kelola semua sumber dalam satu ekstensi** — Aktifkan atau nonaktifkan sumber dari satu ekstensi terpasang sekaligus. Tindakan ini juga mencakup sumber yang tersembunyi oleh pencarian saat ini.
- **Pencarian lokal** — Saat unduhan dan judul Private berbagi penyimpanan, pencarian memeriksa kembali berkas mana yang termasuk pustaka Normal. Ketersediaan berkas lokal juga diperiksa kembali sebelum dibuka.

### 🐞 Perbaikan

- **Pembersihan cadangan lebih aman** — Pembersihan terjadwal memeriksa identitas dan isi dokumen sebelum menghapusnya. Peringatan muncul jika cadangan lama gagal dihapus atau folder tidak dapat diperiksa.
- **Lindungi buku lokal yang sudah ada** — Impor CBZ atau ZIP yang terputus atau tidak valid tidak lagi menimpa buku dengan nama yang sama. Nama berkas panjang tetap memiliki ekstensi saat diekspor ke ZIP.
- **Perpindahan halaman manga** — Saat animasi mati, tombol maju di mode dua halaman kanan ke kiri kini berpindah tepat satu pasangan. Di grup pustaka, Reader memeriksa sisa gambar Webtoon yang panjang sebelum berpindah bab.
- **Markah dan progres baca** — Membuka markah di bab lain kini mengikuti aturan progres baca yang sama meskipun bab tujuan sudah dimuat di latar belakang.
- **Unduh hanya bab pilihan** — Unduhan massal mengikuti pilihan bab dan memberi tahu jika tidak ada bab yang cocok.
- **Saran tetap tersedia saat koneksi bermasalah** — Jika semua permintaan ke sumber gagal, saran yang masih memenuhi pengaturanmu tetap tersedia. Saat menyegarkan secara manual, kamu bisa mencoba lagi.
- **Katalog ekstensi** — Katalog JSON yang valid kini bisa dimuat meski diawali spasi, tab, atau baris kosong.
- **Urungkan di Favorit** — Tombol Urungkan memulihkan keanggotaan kategori yang dihapus oleh tindakan tersebut dan menghormati perubahan yang lebih baru. Mengedit grup tetap mempertahankan penempatannya di kategori tersembunyi.
- **Terjemahan novel** — Perubahan pengaturan terjemahan tetap berupa draf sampai disimpan. Beralih ke alamat asal server yang berbeda memerlukan kunci API baru. Saat memilih teks, Reader menjelaskan cara mengecualikan terjemahan.
- **Dua bab dalam satu tampilan** — Dalam mode dua halaman kanan ke kiri, membuka menu saat dua bab tampil berdampingan kini menjaga penggeser dan posisi tersimpan tetap mengacu ke bab yang sama.
- **Pilihan di Feed** — Mengubah filter Belum Dibaca menghapus pilihan lama. Setelah menghapus beberapa notifikasi sekaligus, gunakan satu tindakan Urungkan untuk memulihkan kelompok itu.
- **Statistik membaca** — Menghapus sesi baca memperbarui ringkasan tahunan di layar statistik yang terbuka. Widget rentetan membaca menghitung hari berturut-turut menurut kalender lokal meski berganti minggu.
- **Filter tersimpan dan pintasan** — Nama filter yang berbeda tidak lagi saling menimpa ketika pengenal internalnya bertabrakan. Pintasan Riwayat yang dinonaktifkan tetap tersembunyi setelah pintasan diperbarui.
- **Sesi sumber** — Ekstensi Mihon dapat memakai cookie masuk sendiri tanpa ditimpa cookie peramban yang tersimpan. Cookie pemblokir dari kunjungan ExHentai yang gagal tidak lagi mengganggu permintaan E-Hentai berikutnya.
- **Pencarian pelacak** — Memilih hasil atau mengulangi pencarian pelacak kini mengikuti kueri aktif meski pencarian lama selesai belakangan.
- **Favorit Private** — Kembali dalam masa tenggang 30 detik membuat sesi tetap terbuka. Jika kamu membatalkan autentikasi ulang, Favorit Private terkunci dan menampilkan alasannya.
- **Sampul kustom** — Permintaan sampul yang gagal bisa diulang saat kamu kembali. Pengeditan sampul kustom kini menggunakan salinan gambar terpisah.
- **Jeda membaca** — Waktu saat Reader tidak aktif tidak lagi dihitung oleh pengatur waktu halaman. Reader melepaskan mesin pembaca teks yang gagal dimulai.
- **Penyimpanan yang sementara tidak tersedia** — Jika penyimpanan sementara tidak tersedia, pemindaian ulang mempertahankan catatan unduhan dari lokasi itu.
- **Dialog pilihan** — Pilihan metadata pelacak tetap terlihat bersama petunjuk untuk memilih kolom yang akan digunakan.
- **Pencarian bab** — Mengatur ulang filter bab kini juga menghapus teks pencarian.

</details>
