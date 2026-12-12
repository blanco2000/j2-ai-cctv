package com.aicctv;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mengambil SATU gambar dari kamera CCTV lewat RTSP (mis. Bardi/Tuya dengan ONVIF aktif).
 * Klien RTSP mini (TCP interleaved) + dekoder H.264/H.265 bawaan Android -> JPEG.
 * Tanpa library tambahan, jalan di Android 5/6.
 */
final class RtspSnapshot {

    private RtspSnapshot() {}

    static byte[] grab(String url, int timeoutMs) throws Exception {
        return new Session(url).run(timeoutMs);
    }

    /** Alamat sub-stream (resolusi kecil) untuk deteksi gerakan: .../101 -> .../102 */
    static String subStream(String url) {
        if (url.endsWith("/101")) return url.substring(0, url.length() - 3) + "102";
        if (url.endsWith("/main")) return url.substring(0, url.length() - 4) + "sub";
        return url;
    }

    // =====================================================================

    private static final class Response {
        int code;
        final Map<String, List<String>> headers = new HashMap<>();
        String body = "";

        String header(String name) {
            List<String> v = headers.get(name.toLowerCase(Locale.US));
            return v == null || v.isEmpty() ? null : v.get(0);
        }
    }

    private static final class Session {
        private final String user, pass, host, baseUrl;
        private final int port;
        private Socket socket;
        private DataInputStream in;
        private OutputStream out;
        private int cseq = 1;
        private String sessionId;
        private String authScheme, realm, nonce, qop, opaque;
        private int nc = 0;

        // codec
        private boolean hevc;
        private byte[] vps, sps, pps;
        private ByteArrayOutputStream fu;
        private final List<byte[]> au = new ArrayList<>();
        private long auTs = -1;
        private MediaCodec codec;
        private long pts = 0;
        private byte[] result;

        Session(String url) throws Exception {
            String u = url.trim();
            if (!u.toLowerCase(Locale.US).startsWith("rtsp://")) {
                throw new Exception("alamat harus diawali rtsp://");
            }
            String rest = u.substring(7);
            int at = rest.lastIndexOf('@');
            int slash = rest.indexOf('/', Math.max(at, 0));
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            String path = slash < 0 ? "/" : rest.substring(slash);
            String userInfo = null;
            int at2 = authority.lastIndexOf('@');
            if (at2 >= 0) {
                userInfo = authority.substring(0, at2);
                authority = authority.substring(at2 + 1);
            }
            if (userInfo != null) {
                int c = userInfo.indexOf(':');
                user = URLDecoder.decode(c < 0 ? userInfo : userInfo.substring(0, c), "UTF-8");
                pass = c < 0 ? "" : URLDecoder.decode(userInfo.substring(c + 1), "UTF-8");
            } else {
                user = "";
                pass = "";
            }
            int colon = authority.lastIndexOf(':');
            if (colon > 0) {
                host = authority.substring(0, colon);
                port = Integer.parseInt(authority.substring(colon + 1));
            } else {
                host = authority;
                port = 554;
            }
            baseUrl = "rtsp://" + host + ":" + port + path;
        }

        byte[] run(int timeoutMs) throws Exception {
            long deadline = SystemClock.elapsedRealtime() + timeoutMs;
            socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), 6000);
                socket.setSoTimeout(6000);
                in = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream(), 65536));
                out = socket.getOutputStream();

                Response r = request("OPTIONS", baseUrl, null);
                r = request("DESCRIBE", baseUrl, "Accept: application/sdp\r\n");
                if (r.code != 200) throw new Exception("DESCRIBE ditolak (" + r.code + ")" + hintFor(r.code));

                String contentBase = r.header("Content-Base");
                if (contentBase == null) contentBase = r.header("Content-Location");
                if (contentBase == null) contentBase = baseUrl;
                String track = parseSdp(r.body, contentBase);

                r = request("SETUP", track, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
                if (r.code != 200) throw new Exception("SETUP ditolak (" + r.code + ")");
                String s = r.header("Session");
                if (s != null) sessionId = s.split(";")[0].trim();

                r = request("PLAY", baseUrl, "Range: npt=0.000-\r\n");
                if (r.code != 200) throw new Exception("PLAY ditolak (" + r.code + ")");

                readFrames(deadline);
                if (result == null) throw new Exception("tidak ada gambar diterima dari kamera (timeout)");
                return result;
            } finally {
                try {
                    if (sessionId != null && out != null) sendOnly("TEARDOWN", baseUrl);
                } catch (Exception ignored) {
                }
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
                if (codec != null) {
                    try {
                        codec.stop();
                    } catch (Exception ignored) {
                    }
                    codec.release();
                }
            }
        }

        private static String hintFor(int code) {
            if (code == 401) return " – username/password salah?";
            if (code == 404) return " – alamat/jalur stream salah?";
            return "";
        }

        // ------------------------------------------------------------- RTSP

        private Response request(String method, String uri, String extra) throws Exception {
            Response r = send(method, uri, extra);
            if (r.code == 401 && authScheme == null) {
                parseAuth(r);
                r = send(method, uri, extra);
            }
            return r;
        }

        private Response send(String method, String uri, String extra) throws Exception {
            writeRequest(method, uri, extra);
            return readResponse();
        }

        private void sendOnly(String method, String uri) throws Exception {
            writeRequest(method, uri, null);
        }

        private void writeRequest(String method, String uri, String extra) throws Exception {
            StringBuilder sb = new StringBuilder();
            sb.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n");
            sb.append("CSeq: ").append(cseq++).append("\r\n");
            sb.append("User-Agent: SmartAICCTV\r\n");
            if (sessionId != null) sb.append("Session: ").append(sessionId).append("\r\n");
            String auth = authHeader(method, uri);
            if (auth != null) sb.append("Authorization: ").append(auth).append("\r\n");
            if (extra != null) sb.append(extra);
            sb.append("\r\n");
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();
        }

        private Response readResponse() throws Exception {
            // lewati paket RTP yang mungkin datang lebih dulu
            int b;
            while ((b = in.read()) == '$') skipInterleaved();
            if (b < 0) throw new IOException("koneksi ditutup kamera");
            String status = ((char) b) + readLine();
            Response r = new Response();
            String[] parts = status.split(" ");
            if (parts.length < 2 || !parts[0].startsWith("RTSP")) {
                throw new IOException("balasan RTSP tidak dikenal: " + status);
            }
            r.code = Integer.parseInt(parts[1].trim());
            String line;
            while (!(line = readLine()).isEmpty()) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.US);
                String v = line.substring(c + 1).trim();
                List<String> list = r.headers.get(k);
                if (list == null) {
                    list = new ArrayList<>();
                    r.headers.put(k, list);
                }
                list.add(v);
            }
            String len = r.header("Content-Length");
            if (len != null) {
                byte[] body = new byte[Integer.parseInt(len.trim())];
                in.readFully(body);
                r.body = new String(body, "UTF-8");
            }
            return r;
        }

        private String readLine() throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) >= 0) {
                if (b == '\n') break;
                if (b != '\r') sb.append((char) b);
            }
            if (b < 0 && sb.length() == 0) throw new IOException("koneksi ditutup kamera");
            return sb.toString();
        }

        private void skipInterleaved() throws IOException {
            in.readUnsignedByte();
            int len = in.readUnsignedShort();
            in.readFully(new byte[len]);
        }

        // ------------------------------------------------------------- auth

        private void parseAuth(Response r) {
            List<String> list = r.headers.get("www-authenticate");
            if (list == null) return;
            String chosen = null;
            for (String v : list) if (v.toLowerCase(Locale.US).startsWith("digest")) chosen = v;
            if (chosen == null) chosen = list.get(0);
            if (chosen.toLowerCase(Locale.US).startsWith("digest")) {
                authScheme = "digest";
                realm = param(chosen, "realm");
                nonce = param(chosen, "nonce");
                qop = param(chosen, "qop");
                opaque = param(chosen, "opaque");
            } else {
                authScheme = "basic";
            }
        }

        private static String param(String h, String name) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile(name + "=\\s*(\"([^\"]*)\"|([^,\\s]*))", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(h);
            if (!m.find()) return null;
            return m.group(2) != null ? m.group(2) : m.group(3);
        }

        private String authHeader(String method, String uri) throws Exception {
            if (authScheme == null) return null;
            if (authScheme.equals("basic")) {
                return "Basic " + Base64.encodeToString((user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5(method + ":" + uri);
            StringBuilder sb = new StringBuilder("Digest username=\"").append(user)
                    .append("\", realm=\"").append(realm)
                    .append("\", nonce=\"").append(nonce)
                    .append("\", uri=\"").append(uri).append('"');
            if (qop != null && qop.contains("auth")) {
                String ncs = String.format(Locale.US, "%08x", ++nc);
                String cnonce = Long.toHexString(System.nanoTime());
                sb.append(", qop=auth, nc=").append(ncs).append(", cnonce=\"").append(cnonce).append('"');
                sb.append(", response=\"").append(md5(ha1 + ":" + nonce + ":" + ncs + ":" + cnonce + ":auth:" + ha2)).append('"');
            } else {
                sb.append(", response=\"").append(md5(ha1 + ":" + nonce + ":" + ha2)).append('"');
            }
            if (opaque != null) sb.append(", opaque=\"").append(opaque).append('"');
            return sb.toString();
        }

        private static String md5(String s) throws Exception {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        }

        // ------------------------------------------------------------- SDP

        private String parseSdp(String sdp, String base) throws Exception {
            boolean inVideo = false;
            String control = null, codecName = null, fmtp = null;
            for (String raw : sdp.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("m=")) {
                    if (inVideo) break;
                    inVideo = line.startsWith("m=video");
                    continue;
                }
                if (!inVideo) continue;
                if (line.startsWith("a=control:")) control = line.substring(10).trim();
                else if (line.startsWith("a=rtpmap:")) codecName = line.substring(9).toUpperCase(Locale.US);
                else if (line.startsWith("a=fmtp:")) fmtp = line;
            }
            if (codecName == null) throw new Exception("kamera tidak mengirim info video (SDP)");
            if (codecName.contains("H265") || codecName.contains("HEVC")) {
                hevc = true;
            } else if (!codecName.contains("H264")) {
                throw new Exception("format video tidak didukung: " + codecName);
            }
            if (fmtp != null) {
                if (hevc) {
                    vps = b64(param(fmtp, "sprop-vps"));
                    sps = b64(param(fmtp, "sprop-sps"));
                    pps = b64(param(fmtp, "sprop-pps"));
                } else {
                    String sets = param(fmtp, "sprop-parameter-sets");
                    if (sets != null) {
                        String[] p = sets.split(",");
                        sps = b64(p[0]);
                        if (p.length > 1) pps = b64(p[1]);
                    }
                }
            }
            if (control == null || control.equals("*")) return base;
            if (control.toLowerCase(Locale.US).startsWith("rtsp://")) return control;
            return base.endsWith("/") ? base + control : base + "/" + control;
        }

        private static byte[] b64(String s) {
            if (s == null || s.isEmpty()) return null;
            try {
                return Base64.decode(s.trim(), Base64.DEFAULT);
            } catch (Exception e) {
                return null;
            }
        }

        // ------------------------------------------------------------- RTP

        private void readFrames(long deadline) throws Exception {
            while (result == null && SystemClock.elapsedRealtime() < deadline) {
                int b = in.read();
                if (b < 0) throw new IOException("koneksi ditutup kamera");
                if (b == '$') {
                    int ch = in.readUnsignedByte();
                    int len = in.readUnsignedShort();
                    byte[] pkt = new byte[len];
                    in.readFully(pkt);
                    if (ch == 0) onRtp(pkt);
                } else if (b == 'R') {
                    // balasan RTSP (mis. keep-alive) di tengah stream
                    readLine();
                    String line;
                    int cl = 0;
                    while (!(line = readLine()).isEmpty()) {
                        if (line.toLowerCase(Locale.US).startsWith("content-length:")) {
                            cl = Integer.parseInt(line.substring(15).trim());
                        }
                    }
                    if (cl > 0) in.readFully(new byte[cl]);
                }
            }
        }

        private void onRtp(byte[] p) throws Exception {
            if (p.length < 12) return;
            int cc = p[0] & 0x0f;
            boolean ext = (p[0] & 0x10) != 0;
            boolean pad = (p[0] & 0x20) != 0;
            boolean marker = (p[1] & 0x80) != 0;
            long ts = ((p[4] & 0xffL) << 24) | ((p[5] & 0xff) << 16) | ((p[6] & 0xff) << 8) | (p[7] & 0xff);
            int off = 12 + cc * 4;
            int end = p.length;
            if (pad) end -= p[p.length - 1] & 0xff;
            if (ext && off + 4 <= end) {
                int extLen = ((p[off + 2] & 0xff) << 8) | (p[off + 3] & 0xff);
                off += 4 + extLen * 4;
            }
            if (off >= end) return;

            if (auTs != -1 && ts != auTs) flushAu();
            auTs = ts;
            if (hevc) depackH265(p, off, end);
            else depackH264(p, off, end);
            if (marker) flushAu();
        }

        private void depackH264(byte[] p, int off, int end) {
            int type = p[off] & 0x1f;
            if (type >= 1 && type <= 23) {
                nal(copy(p, off, end));
            } else if (type == 24) { // STAP-A
                int i = off + 1;
                while (i + 2 <= end) {
                    int n = ((p[i] & 0xff) << 8) | (p[i + 1] & 0xff);
                    i += 2;
                    if (n <= 0 || i + n > end) break;
                    nal(copy(p, i, i + n));
                    i += n;
                }
            } else if (type == 28 && off + 2 <= end) { // FU-A
                int h = p[off + 1] & 0xff;
                if ((h & 0x80) != 0) {
                    fu = new ByteArrayOutputStream();
                    fu.write((p[off] & 0xe0) | (h & 0x1f));
                }
                if (fu != null) fu.write(p, off + 2, end - off - 2);
                if ((h & 0x40) != 0 && fu != null) {
                    nal(fu.toByteArray());
                    fu = null;
                }
            }
        }

        private void depackH265(byte[] p, int off, int end) {
            if (off + 2 > end) return;
            int type = (p[off] >> 1) & 0x3f;
            if (type < 48) {
                nal(copy(p, off, end));
            } else if (type == 48) { // AP
                int i = off + 2;
                while (i + 2 <= end) {
                    int n = ((p[i] & 0xff) << 8) | (p[i + 1] & 0xff);
                    i += 2;
                    if (n <= 0 || i + n > end) break;
                    nal(copy(p, i, i + n));
                    i += n;
                }
            } else if (type == 49 && off + 3 <= end) { // FU
                int h = p[off + 2] & 0xff;
                if ((h & 0x80) != 0) {
                    fu = new ByteArrayOutputStream();
                    fu.write((p[off] & 0x81) | ((h & 0x3f) << 1));
                    fu.write(p[off + 1]);
                }
                if (fu != null) fu.write(p, off + 3, end - off - 3);
                if ((h & 0x40) != 0 && fu != null) {
                    nal(fu.toByteArray());
                    fu = null;
                }
            }
        }

        private static byte[] copy(byte[] p, int from, int to) {
            byte[] r = new byte[to - from];
            System.arraycopy(p, from, r, 0, r.length);
            return r;
        }

        private void nal(byte[] n) {
            if (n.length == 0) return;
            if (hevc) {
                int t = (n[0] >> 1) & 0x3f;
                if (t == 32) vps = n;
                else if (t == 33) sps = n;
                else if (t == 34) pps = n;
                else au.add(n);
            } else {
                int t = n[0] & 0x1f;
                if (t == 7) sps = n;
                else if (t == 8) pps = n;
                else au.add(n);
            }
        }

        private boolean isKey(byte[] n) {
            if (hevc) {
                int t = (n[0] >> 1) & 0x3f;
                return t >= 16 && t <= 21;
            }
            return (n[0] & 0x1f) == 5;
        }

        // ------------------------------------------------------------- decode

        private void flushAu() throws Exception {
            if (au.isEmpty()) return;
            List<byte[]> nals = new ArrayList<>(au);
            au.clear();

            boolean key = false;
            for (byte[] n : nals) if (isKey(n)) key = true;

            if (codec == null) {
                if (!key || sps == null || pps == null || (hevc && vps == null)) return; // tunggu keyframe
                startCodec();
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            if (key) { // sertakan parameter set sebelum keyframe
                if (hevc) annexB(buf, vps);
                annexB(buf, sps);
                annexB(buf, pps);
            }
            for (byte[] n : nals) annexB(buf, n);
            feed(buf.toByteArray());
            drain();
        }

        private static void annexB(ByteArrayOutputStream b, byte[] n) {
            b.write(0);
            b.write(0);
            b.write(0);
            b.write(1);
            b.write(n, 0, n.length);
        }

        private void startCodec() throws Exception {
            String mime = hevc ? "video/hevc" : "video/avc";
            int w = 1920, h = 1080;
            if (!hevc) {
                int[] wh = H264Sps.size(sps);
                if (wh != null) {
                    w = wh[0];
                    h = wh[1];
                }
            }
            MediaFormat f = MediaFormat.createVideoFormat(mime, w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(f, null, null, 0);
            codec.start();
        }

        private void feed(byte[] data) {
            int idx = codec.dequeueInputBuffer(200_000);
            if (idx < 0) return;
            ByteBuffer ib = codec.getInputBuffer(idx);
            ib.clear();
            int n = Math.min(data.length, ib.remaining());
            ib.put(data, 0, n);
            codec.queueInputBuffer(idx, 0, n, pts, 0);
            pts += 100_000;
        }

        private void drain() throws Exception {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            for (int i = 0; i < 5 && result == null; i++) {
                int idx = codec.dequeueOutputBuffer(info, 50_000);
                if (idx >= 0) {
                    if (info.size > 0) {
                        Image img = codec.getOutputImage(idx);
                        if (img != null) {
                            result = toJpeg(img);
                            img.close();
                        } else {
                            codec.releaseOutputBuffer(idx, false);
                            throw new Exception("dekoder HP tidak memberi gambar (format warna tidak didukung)");
                        }
                    }
                    codec.releaseOutputBuffer(idx, false);
                } else if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break;
                }
            }
        }

        private static byte[] toJpeg(Image img) {
            Rect crop = img.getCropRect();
            int w = crop.width() & ~1, h = crop.height() & ~1;
            Image.Plane[] pl = img.getPlanes();
            byte[] nv21 = new byte[w * h * 3 / 2];

            ByteBuffer y = pl[0].getBuffer();
            int yRow = pl[0].getRowStride(), yPix = pl[0].getPixelStride();
            int pos = 0;
            for (int r = 0; r < h; r++) {
                int base = (r + crop.top) * yRow + crop.left * yPix;
                if (yPix == 1) {
                    y.position(base);
                    y.get(nv21, pos, w);
                    pos += w;
                } else {
                    for (int c = 0; c < w; c++) nv21[pos++] = y.get(base + c * yPix);
                }
            }
            ByteBuffer u = pl[1].getBuffer(), v = pl[2].getBuffer();
            int uRow = pl[1].getRowStride(), uPix = pl[1].getPixelStride();
            int vRow = pl[2].getRowStride(), vPix = pl[2].getPixelStride();
            for (int r = 0; r < h / 2; r++) {
                int cr = r + crop.top / 2;
                for (int c = 0; c < w / 2; c++) {
                    int cc = c + crop.left / 2;
                    nv21[pos++] = v.get(cr * vRow + cc * vPix);
                    nv21[pos++] = u.get(cr * uRow + cc * uPix);
                }
            }
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            yuv.compressToJpeg(new Rect(0, 0, w, h), 85, out);
            return out.toByteArray();
        }
    }

    /** Membaca lebar & tinggi dari SPS H.264. */
    static final class H264Sps {
        private final byte[] d;
        private int bit;

        private H264Sps(byte[] d) {
            this.d = d;
        }

        static int[] size(byte[] sps) {
            try {
                ByteArrayOutputStream rb = new ByteArrayOutputStream();
                for (int i = 1; i < sps.length; i++) { // lewati header NAL, buang byte emulasi 0x03
                    if (i >= 3 && sps[i] == 3 && sps[i - 1] == 0 && sps[i - 2] == 0) continue;
                    rb.write(sps[i]);
                }
                H264Sps r = new H264Sps(rb.toByteArray());
                int profile = r.u(8);
                r.u(16);
                r.ue();
                int chroma = 1;
                if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44
                        || profile == 83 || profile == 86 || profile == 118 || profile == 128
                        || profile == 138 || profile == 139 || profile == 134 || profile == 135) {
                    chroma = r.ue();
                    if (chroma == 3) r.u(1);
                    r.ue();
                    r.ue();
                    r.u(1);
                    if (r.u(1) == 1) {
                        for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) {
                            if (r.u(1) == 1) {
                                int size = i < 6 ? 16 : 64, last = 8, next = 8;
                                for (int j = 0; j < size; j++) {
                                    if (next != 0) next = (last + r.se() + 256) % 256;
                                    if (next != 0) last = next;
                                }
                            }
                        }
                    }
                }
                r.ue();
                int pocType = r.ue();
                if (pocType == 0) {
                    r.ue();
                } else if (pocType == 1) {
                    r.u(1);
                    r.se();
                    r.se();
                    int n = r.ue();
                    for (int i = 0; i < n; i++) r.se();
                }
                r.ue();
                r.u(1);
                int wMbs = r.ue() + 1;
                int hMap = r.ue() + 1;
                int frameMbsOnly = r.u(1);
                if (frameMbsOnly == 0) r.u(1);
                r.u(1);
                int cl = 0, cr = 0, ct = 0, cb = 0;
                if (r.u(1) == 1) {
                    cl = r.ue();
                    cr = r.ue();
                    ct = r.ue();
                    cb = r.ue();
                }
                int w = wMbs * 16 - (cl + cr) * 2;
                int h = (2 - frameMbsOnly) * hMap * 16 - (ct + cb) * 2 * (2 - frameMbsOnly);
                if (w < 16 || h < 16 || w > 8192 || h > 8192) return null;
                return new int[]{w, h};
            } catch (Exception e) {
                return null;
            }
        }

        private int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int b = (d[bit >> 3] >> (7 - (bit & 7))) & 1;
                bit++;
                v = (v << 1) | b;
            }
            return v;
        }

        private int ue() {
            int zeros = 0;
            while (u(1) == 0) zeros++;
            return (1 << zeros) - 1 + (zeros == 0 ? 0 : u(zeros));
        }

        private int se() {
            int k = ue();
            return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2);
        }
    }
}
