# Miyorare | Focused Discovery diagnostic exception v2

Paket review lokal untuk [Noirero/Miyorare #1085](https://github.com/Noirero/Miyorare/pull/1085). Workflow berbahasa Inggris dan bersifat diagnostic-only. Paket ini menunggu independent review dan otorisasi eksekusi. Referensi historis adalah [run 46259283577, job 141336865875](https://github.com/Noirero/Miyorare/actions/runs/46259283577/job/141336865875).

| Baseline | SHA |
|---|---|
| #1085, exact source candidate | 165b7462cde9a86672e3d789726f5b58956cd333 |
| Amain2 dan parent kandidat | 75eca5ecae4e4157e5bf664ef59ca5c763e0ecb2 |
| main | 33721b2eeb4eb789d43e99843242734be1d29020 |

## Keputusan dan biaya

**A — preflight pada boot terpisah, lalu diagnostic hanya sesudah approval** dipilih. Preflight memakai synthetic Android Settings, tanpa Gradle build atau instrumentation. Diagnostic membangun APK kandidat sebelum boot seperti run historis. Setiap stage memakai satu boot. Diagnostic memeriksa kembali fingerprint, revisi image, ABI, build type, permission, flags, boot ID, skala animasi, Perfetto, dan empat produser pada guest aktual. Build hanya dimulai setelah verifikasi receipt, run, dan byte artefak preflight yang disetujui. Drift menghentikan pekerjaan, tanpa mengganti image, mengulang, atau pindah kandidat.

**B — preflight pada boot yang sama sebelum build** menghemat satu startup dan menghilangkan drift antar-guest. Namun boot sebelum build menambah umur guest dan mengubah urutan build → boot yang digunakan saat failure. Synthetic Settings dan trace preflight juga mengubah aktivitas sistem sebelum prelude. Kelebihan biaya B kurang bernilai untuk signature timing ini.

Kisaran untuk perencanaan adalah **5–15 menit preflight**, **45–70 menit diagnostic** dan **50–85 menit CI total** bila kedua tahap berjalan. Job historis memerlukan sekitar 47 menit. Download emulator yang dipin, cache read-only, resolver, dan beban runner dapat mengubah durasi. Cap 15 menit untuk preflight dan 90 menit untuk diagnostic. Preflight merekam 12 detik, dengan batas diagnostic 180 detik dan buffer awal 64 MiB. Durasi, overhead, dan kecukupan buffer belum terukur untuk capture ini.

## Review, staging, dan activation

1. Verifikasi digest ZIP dan semua payload melalui **MANIFEST.json**. Review workflow dan package pada commit staging lokal yang merupakan **satu commit** langsung di atas kandidat. Letakkan YAML di **.github/workflows/discovery-focused-exception.yml**, dan seluruh file lain di **.github/diagnostics/discovery-focused/**. Jangan letakkan lagi salinan YAML di folder package itu. Branch staging tetap lokal. Review SHA staging dan daftar file sebelum otorisasi.
2. Refresh ketiga ref serta audit trigger sebelum setiap activation. **activation-audit.json** mencatat snapshot 26 workflow pada masing-masing main, Amain2 dan kandidat. Push branch yang ada masing-masing hanya mencakup main atau Amain2. Tidak ada trigger create, dan nama workflow diagnostic ini tidak tercantum pada workflow_run Miyori. Tidak ada PR, merge, tag, atau update ke branch yang ada. Jadwal runtime pack berlaku di default branch.
3. Sesudah otorisasi preflight, owner dapat mengaktifkan **diagnostic/discovery-1085-preflight-v2** dengan **pembuatan ref melalui push commit lengkap yang telah direview**. Workflow menerima hanya push pembuatan ref oleh Noirero, attempt 1. Membuat ref dulu lalu mengirim file kemudian tidak memenuhi kontrak. Jangan menulis ke default branch untuk dispatch. Jangan menghapus dan membuat ulang ref untuk mengulang eksekusi.
4. Jika guest resmi debug memerlukan ADB root, otorisasi langkah tersebut **secara terpisah** sebelum activation ref yang bersangkutan. File opsional **debug-access.json** dibuat oleh owner di direktori package, dengan field persis **allow_android_debug_adb_root** bernilai JSON true, **execution_ref** bernilai nama ref tanpa refs/heads/, dan **candidate** bernilai exact candidate di atas. Tanpa file itu guest non-root berhenti. Script memakai prosedur Android debug resmi, memverifikasi guest setelah reconnect, dan mempertahankan SELinux Enforcing. Workflow berhenti jika runner tidak punya akses KVM yang sah.
5. Review run dan artefak preflight. Cocokkan commit ref preflight, manifest, fingerprint, target, clock, loss, dan hasil validasi pada trace. Setelah diagnostic disetujui terpisah, owner menyiapkan **preflight-approval.json** dalam execution commit diagnostic dengan lima field berikut.

   | Field | Nilai yang diperiksa |
   |---|---|
   | **run_id**, **artifact_id** | ID numerik run preflight pertama yang sukses dan artefaknya |
   | **head_sha** | SHA commit preflight yang direview |
   | **artifact_sha256** | SHA-256 ZIP artefak GitHub yang direview, tanpa prefiks sha256: |
   | **receipt_sha256** | SHA-256 file preflight-receipt.json persis di dalam ZIP |

   Pada **diagnostic/discovery-1085-once-v2**, job memverifikasi metadata melalui GitHub REST read-only sebelum build. ZIP yang terunduh harus cocok dengan digest yang disetujui. Receipt dan trace di dalamnya diverifikasi terhadap manifest, kandidat, commit, run, dan digest. Token Actions hanya dikirim ke API GitHub pada langkah ini. Redirect HTTPS untuk arsip tidak meneruskan token. Receipt dan approval baru dibuat setelah preflight diotorisasi, sehingga keduanya berada di luar ZIP paket. Ref diagnostic tetap memiliki tepat satu parent, yaitu kandidat. Guest berbeda atau drift trace capability menghentikan suite.
6. Jangan menjalankan ulang atau meningkatkan buffer setelah outcome yang tidak dapat dinilai. Review bukti yang diterima. Mandatory PR CI, collector, classifier, protected paths, dan branch policy tetap berlaku.

## Execution contract

- APK build memakai empat task exact CI, kemudian emulator API 35 Google APIs x86_64, Pixel 2, build 16970787 dengan KVM, SwiftShader, no snapshot, dan skala animasi awal nol. Runner memeriksa konfigurasi dan flags proses. Image API 35/Google APIs tetap dipilih SDK Manager yang dipin di level action, dengan revisi dan guest fingerprint diperiksa antar-stage. Fingerprint image pada run historis belum terbukti. Revisi host runner, waktu dan kebijakan cache bukan reproduksi bit-for-bit.
- Selector asli dengan **--full** harus menghasilkan tepat 62 kelas dalam urutan historis. Kedua flags historis harus true. Prelude yang dijalankan pada boot diagnostic adalah isolation **61** melalui helper asli (termasuk Gradle assemble tambahan yang memang ada di helper), migration **batch/annotation/prepare/reopen**, dan T01 **1** dengan checker exact R1 yang sama. Satu build APK utama sebelum boot tidak menyiratkan hanya satu proses Gradle secara keseluruhan. Empat invokasi migrasi memakai satu instalasi target sesuai helper asli. Tidak ada reset tambahan di antara stage.
- Script menghasilkan dua salinan Bash disposable di luar checkout. Salinan selector berhenti jika launcher/ANR berbeda, sehingga recovery force-stop Launcher dan targeted CategorySets yang tidak terjadi di run historis tidak bisa berjalan. Jalur penuh memanggil satu observer. Salinan collector mempertahankan continuous logcat, status asli, resource monitor dan MediaStore Downloads capture. Timestamp logcat format epoch/usec untuk korelasi. Cabang retry ADB offline/incomplete dihapus dari salinan dan dmesg dibaca tanpa sudo. Helper asli tidak ditulis.
- Observer memeriksa manifest prelude dan boot ID aktual lalu memulai Gradle yang sama tepat sekali. Capture dimulai hanya pada TestRunner start **gearOpensSettingsOnlyAndPreservesFavouritesSearchBack** dari class dan PID yang cocok. Urutan historis JUnit index 481–484 dan marker Local readiness harus cocok. Run historis memberi sekitar 70 detik dari marker awal ke readiness. Trace mengalir ke host via ADB shell v2 tanpa file guest, berhenti pada deadline guest, dan disimpan dalam karantina sampai trace selesai dan lolos validasi. Hanya file trace valid yang dipindah ke path unggahan eksplisit. Timeout membersihkan proses ADB milik observer. Existing pre-teardown capture masih dibuat oleh Kotlin, sementara READY atau timeout tetap diputuskan oleh test yang asli.
- Validator membaca subset wire schema r36. Periksa SHA-256, format, embedded config, service start/stop, packet dan buffer loss, dua clock snapshots, serta payload keempat sumber dan layer input milik MainActivity dalam fase launch Local hingga readiness. Marker peluncuran ActivityTaskManager dan konfirmasi setelah launch berasal dari log existing. Untuk failure, sesi juga harus mencakup start hingga complete pada capture ID yang sama sebelum TestRunner finish. Clock logcat adalah UNIX epoch guest. Perfetto timestamps yang dipakai adalah BOOTTIME guest. Writer loss, overwrite, timestamp drift, interval meleset, atau metadata alpha/input pada layer target yang hilang membuat bukti inkomplet. Clock host dan uptime di nama file capture hanya membantu provenance. Trace 180 detik dapat menambah beban pada failure intermiten.
- Preflight menstimulasi satu open dan close synthetic Settings di boot khusus untuk menguji kualitas metadata. Baca trace dengan Winscope pada perangkat reviewer. Periksa entry release AOSP Android 15 r36, karena dukungan WindowManager ini tidak ada pada r1. Guest yang gagal mendaftar produser, mengeluarkan packet yang diharapkan, atau menyediakan official debug access harus tetap HOLD. Runtime dapat fail-closed pada varian format atau guest yang tidak setara.
- Trace berisi window/layer/transaction/transition metadata pada emulator CI synthetic. **android.input.inputevent** tidak digunakan. Tidak ada akun pribadi atau secret injection. Workflow memakai permissions contents: read dan actions: read, checkout tanpa credential persist, pin SHA action, cache Gradle read-only, dan upload evidence terbatas 3 hari. APK, APK signer, full device logcat, dan raw kernel dump tidak diunggah. Scope pre-teardown hanya empat file kasus Local dengan header dan isi dump yang valid serta screenshot PNG lengkap. Trace invalid termasuk raw input, format rusak, dan cakupan tidak cukup tetap di karantina yang tidak termasuk allowlist unggahan. Anggap artefak dapat diakses pengguna GitHub berizin pada repository publik.

## Outcome dan independent review

| Outcome | Keputusan |
|---|---|
| MATCHING_FAILURE_REVIEW_REQUIRED | Timeout Local dengan frame readiness dan state focus/lifecycle historis yang cocok, serta bukti minimum lengkap. Review manual tetap diperlukan. |
| MATCHING_FAILURE_INSUFFICIENT_EVIDENCE | Timeout Local yang sama, dengan bukti yang tidak cukup untuk rekomendasi corrective change. |
| PASS_NO_REPRODUCTION | Suite selesai dan lulus tanpa failure signature. Ini tidak mengidentifikasi akar masalah. |
| INVALID_OR_INCOMPLETE | Identity, capability, prelude, count, exit, marker, atau trace tidak memenuhi kontrak. |

Reviewer hanya dapat menyatakan **matching failure with actionable causal evidence** setelah mengidentifikasi urutan publikasi WindowManager → transaksi/transition serta perubahan alpha/visibility pada layer/leash yang relevan → input-window eligibility, dengan ID window/layer yang sama dan evidence InputDispatcher sebelum teardown. Cocokkan snapshot tersebut sebagai pengambilan berurutan. Jika timeline belum membedakan producer dari efek downstream atau trace hilang di sekitar perubahan, hasil tetap insufficient. Diagnostic tidak dapat mengesahkan corrective change, waiver, atau mandatory exact-head validation.

## Recheck lokal

- Python 3.11+ untuk host dan fixture. Jalankan **python3 -m unittest -v test_contract** dari direktori paket. Dengan disposable checkout exact candidate, isi **DISCOVERY_TEST_CANDIDATE** untuk dua tes yang meregenerasi selector dan menjalankan Bash collector pada mock transport.
- Jalankan **actionlint discovery-focused-exception.yml**. Parse **discovery.pbtxt** sebagai **perfetto.protos.TraceConfig** memakai **protoc --encode** dan merged config schema Android 15 r36. Ulangi setelah substitusi tunggal duration_ms untuk konfigurasi preflight.
- Cek MANIFEST.json terhadap SHA-256 setiap file. Key workflow menggunakan lokasi pemasangan repository, sedangkan nama file dalam ZIP adalah basename. Manifest tidak memuat digest dirinya sendiri. ZIP dan manifest memiliki digest eksternal pada laporan delivery.
- Tidak ada Gradle build, startup emulator, ADB, trace runtime, atau aktivasi workflow dalam persiapan ini. Pemeriksaan mock tidak membuktikan runtime capture.

Rujukan platform. [AOSP Android 15 Winscope](https://source.android.com/docs/core/graphics/winscope/capture/adb), [Android 15 r36 schema](https://android.googlesource.com/platform/external/perfetto/+/refs/tags/android-15.0.0_r36/protos/perfetto/), [Perfetto clock domains](https://perfetto.dev/docs/concepts/clock-sync), [Perfetto buffer statistics](https://perfetto.dev/docs/concepts/buffers), [GitHub push events](https://docs.github.com/actions/using-workflows/events-that-trigger-workflows#push).
