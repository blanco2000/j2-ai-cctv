# Smart AI CCTV (Samsung Galaxy J2 Prime)

Mengubah HP lama Samsung Galaxy J2 Prime (Android 6.0.1) menjadi CCTV pintar yang bisa diajak ngobrol lewat Telegram.
Anda bertanya di Telegram → HP memotret → Gemini membaca foto → jawaban + foto dikirim balik.

Contoh (kamera di ruang tengah):
- "ada orang di ruang tengah?" → foto + "Tidak ada orang, lampu menyala dan TV mati."
- "kucingnya lagi ngapain?" → foto + jawaban dari foto terbaru

Sumber gambar bisa **kamera HP J2 Prime** atau **kamera CCTV WiFi yang mendukung ONVIF/RTSP**, misalnya Bardi. Kamera CCTV jauh lebih bagus untuk malam hari karena punya lampu inframerah.

## Fitur
- **Tanya bebas**: setiap pesan teks memicu foto baru, lalu dijawab AI berdasarkan foto itu. Ingat 6 tanya-jawab terakhir, jadi pertanyaan lanjutan ("kalau sekarang?") tetap nyambung.
- **/foto**: foto + penjelasan kondisi (ada orang, lampu, pintu/jendela, hal tidak biasa).
- **/fotosaja**: foto tanpa AI (hemat kuota).
- **/pantau 30**: laporan foto otomatis tiap N menit (minimal 5). **/stop** untuk berhenti.
- **/jaga_on** / **/jaga_off**: deteksi gerakan. Gemini menyaring gerakan, jadi peringatan hanya dikirim kalau ada orang, bukan kucing atau gorden. Cocok saat rumah kosong.
- **/flash_on** / **/flash_off**: pakai flash saat memotret malam (khusus kamera HP).
- **/status**: baterai, suhu, status fitur.
- **/reset**: hapus riwayat obrolan.
- Hanya ID Telegram yang diizinkan yang bisa memakai bot.
- Berjalan sebagai service latar belakang: layar boleh mati, menyala otomatis setelah HP restart.

## Unduh APK
1. Buka tab **Actions** di repo ini → pilih run terbaru **Build AI CCTV APK** yang sukses.
2. Di bagian **Artifacts**, unduh **SmartAICCTV-J2Prime** (file zip) lalu ekstrak `app-debug.apk`.
3. Pindahkan ke J2 Prime dan pasang (izinkan *Sumber tidak dikenal* di Pengaturan > Keamanan).

## Persiapan
1. **Bot Telegram**: buat lewat @BotFather, salin token-nya. Buka bot Anda lalu tekan **Start**.
2. **ID Telegram Anda**: kirim pesan apa saja ke bot setelah aplikasi berjalan. Kalau ID belum diisi, bot membalas dengan ID Anda. Bisa juga cek lewat @userinfobot.
3. **Gemini API key** dari Google AI Studio.

## Pemasangan di HP
1. Buka aplikasi **Smart AI CCTV**, izinkan akses kamera.
2. Isi Gemini API Key, Bot Token, ID Telegram, dan lokasi kamera (misal "ruang tengah rumah").
3. Tekan **SIMPAN & MULAI**. Telegram akan menerima pesan "CCTV J2 Prime online".
4. Tekan **Matikan optimasi baterai** lalu pilih aplikasi ini → *Jangan optimalkan*.
5. Kirim `/foto`. Jika fotonya miring, ubah **Putar foto** (biasanya 90 jika HP dipasang tegak), lalu SIMPAN & MULAI lagi.

## Memakai kamera CCTV Bardi (RTSP/ONVIF)
1. Di aplikasi Bardi: pilih kamera → Pengaturan → **Onvif** → nyalakan **Onvif Switch**, lalu **Reset Password** dan buat password. Catat **IP address**.
2. Alamat yang berhasil untuk Bardi:
   `rtsp://admin:PASSWORD@IP-KAMERA:8554/Streaming/Channels/101`
   (Uji dulu di aplikasi VLC kalau ragu.)
3. Di aplikasi Smart AI CCTV: **Sumber kamera** → *Kamera CCTV*, isi alamat RTSP, tekan **Tes kamera CCTV**. Gambar dari kamera akan tampil di layar.
4. Tekan **SIMPAN & MULAI**.

Catatan:
- J2 Prime harus tersambung ke WiFi yang sama dengan kamera.
- Kunci IP kamera di router (*DHCP reservation*) supaya alamatnya tidak berubah.
- Kalau tes gagal di stream utama (`/101`), coba stream kecil `/102`.
- Deteksi gerakan memakai stream kecil (`/102`) dan mengecek kira-kira tiap 10 detik.
- Kalau password mengandung simbol seperti `@`, `:`, atau `/`, ganti dengan versi kode URL-nya (`@` → `%40`, `:` → `%3A`, `/` → `%2F`).

## Tips & keamanan
- Biarkan HP tercolok charger dan pakai WiFi yang stabil.
- **Baterai lama yang dicas terus bisa menggembung.** Pasang di tempat teduh dan berventilasi, cek `/status` (peringatan muncul jika suhu ≥ 45°C), dan periksa fisik baterai secara berkala. Kalau baterai sudah menggembung, jangan dipakai lagi.
- `/jaga_on` membuat kamera menyala terus, jadi HP lebih hangat dan lebih banyak memakai kuota Gemini.
- Model default `gemini-flash-latest` selalu mengikuti model Flash terbaru. Kalau muncul error model tidak ditemukan, isi nama model lain dari Google AI Studio.
- API key tersimpan di HP saja (SharedPreferences privat), tidak ada di kode.

## Struktur kode
- `MainActivity` – layar pengaturan
- `CctvService` – service latar depan: polling Telegram, perintah, laporan rutin, deteksi gerakan
- `CameraHelper` – kamera HP tanpa layar (API Camera lama, stabil di Android 6) + deteksi gerakan
- `RtspSnapshot` – klien RTSP mini + dekoder H.264/H.265 bawaan Android untuk mengambil satu gambar dari kamera CCTV
- `Thumb` – pembanding gambar untuk deteksi gerakan kamera CCTV
- `TelegramApi`, `GeminiApi`, `Http` – pemanggilan API tanpa library tambahan
- `BootReceiver` – menyala otomatis setelah restart
