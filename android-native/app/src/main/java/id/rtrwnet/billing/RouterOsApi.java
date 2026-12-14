package id.rtrwnet.billing;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class RouterOsApi implements Closeable {
    private final Socket socket = new Socket();
    private BufferedInputStream input;
    private BufferedOutputStream output;
    private boolean connected;

    static RouterOsApi login(String host, int port, String username, String password) throws Exception {
        RouterOsApi api = new RouterOsApi();
        try {
            api.socket.connect(new InetSocketAddress(host, port), 6000);
            api.socket.setSoTimeout(10000);
            api.socket.setTcpNoDelay(true);
            api.input = new BufferedInputStream(api.socket.getInputStream());
            api.output = new BufferedOutputStream(api.socket.getOutputStream());
            List<List<String>> response = api.exchange("/login", words("=name=" + username, "=password=" + password));
            boolean done = containsDone(response);
            String challenge = findValue(response, "ret");
            if (challenge != null) {
                byte[] challengeBytes = hexToBytes(challenge);
                byte[] passwordBytes = password.getBytes("UTF-8");
                byte[] input = new byte[1 + passwordBytes.length + challengeBytes.length];
                System.arraycopy(passwordBytes, 0, input, 1, passwordBytes.length);
                System.arraycopy(challengeBytes, 0, input, 1 + passwordBytes.length, challengeBytes.length);
                byte[] digest = MessageDigest.getInstance("MD5").digest(input);
                response = api.exchange("/login", words("=name=" + username, "=response=00" + toHex(digest)));
                done = containsDone(response);
            }
            if (!done) throw new IOException(errorMessage(response, "RouterOS menolak login API."));
            api.connected = true;
            return api;
        } catch (Exception error) {
            api.close();
            throw error;
        }
    }

    List<Map<String, String>> query(String command, String... words) throws IOException {
        List<List<String>> response = exchange(command, words(words));
        List<Map<String, String>> rows = new ArrayList<>();
        Map<String, String> row = null;
        for (List<String> sentence : response) {
            if (sentence.isEmpty()) continue;
            String kind = sentence.get(0);
            if ("!re".equals(kind)) {
                row = new LinkedHashMap<>();
                readAttributes(sentence, row);
                rows.add(row);
            } else if ("!trap".equals(kind) || "!fatal".equals(kind)) {
                throw new IOException(errorMessage(response, "Perintah RouterOS gagal: " + command));
            }
        }
        return rows;
    }

    void execute(String command, Map<String, String> fields) throws IOException {
        List<String> words = new ArrayList<>();
        if (fields != null) {
            for (Map.Entry<String, String> field : fields.entrySet()) {
                words.add("=" + field.getKey() + "=" + (field.getValue() == null ? "" : field.getValue()));
            }
        }
        List<List<String>> response = exchange(command, words);
        if (!containsDone(response)) {
            throw new IOException(errorMessage(response, "RouterOS tidak menyelesaikan perintah: " + command));
        }
    }

    String identity() throws IOException {
        List<Map<String, String>> rows = query("/system/identity/print");
        if (rows.isEmpty()) return "MikroTik";
        String name = rows.get(0).get("name");
        return name == null ? "MikroTik" : name;
    }

    private List<List<String>> exchange(String command, List<String> args) throws IOException {
        if (socket.isClosed() || output == null || input == null) throw new IOException("Koneksi RouterOS tertutup.");
        writeWord(command);
        for (String word : args) writeWord(word);
        writeLength(0);
        output.flush();
        List<List<String>> sentences = new ArrayList<>();
        while (true) {
            List<String> sentence = new ArrayList<>();
            while (true) {
                int length = readLength();
                if (length == 0) break;
                byte[] bytes = new byte[length];
                readFully(bytes);
                sentence.add(new String(bytes, "UTF-8"));
            }
            if (sentence.isEmpty()) continue;
            sentences.add(sentence);
            String kind = sentence.get(0);
            if ("!done".equals(kind) || "!trap".equals(kind) || "!fatal".equals(kind)) break;
        }
        return sentences;
    }

    private void writeWord(String value) throws IOException {
        byte[] bytes = value.getBytes("UTF-8");
        writeLength(bytes.length);
        output.write(bytes);
    }

    private void writeLength(int length) throws IOException {
        if (length < 0x80) {
            output.write(length);
        } else if (length < 0x4000) {
            output.write((length >> 8) | 0x80);
            output.write(length);
        } else if (length < 0x200000) {
            output.write((length >> 16) | 0xC0);
            output.write(length >> 8);
            output.write(length);
        } else if (length < 0x10000000) {
            output.write((length >> 24) | 0xE0);
            output.write(length >> 16);
            output.write(length >> 8);
            output.write(length);
        } else {
            output.write(0xF0);
            output.write(length >> 24);
            output.write(length >> 16);
            output.write(length >> 8);
            output.write(length);
        }
    }

    private int readLength() throws IOException {
        int first = input.read();
        if (first < 0) throw new IOException("Koneksi RouterOS terputus.");
        if ((first & 0x80) == 0) return first;
        if ((first & 0xC0) == 0x80) return ((first & 0x3F) << 8) | readByte();
        if ((first & 0xE0) == 0xC0) return ((first & 0x1F) << 16) | (readByte() << 8) | readByte();
        if ((first & 0xF0) == 0xE0) return ((first & 0x0F) << 24) | (readByte() << 16) | (readByte() << 8) | readByte();
        return (readByte() << 24) | (readByte() << 16) | (readByte() << 8) | readByte();
    }

    private int readByte() throws IOException {
        int value = input.read();
        if (value < 0) throw new IOException("Respons RouterOS terpotong.");
        return value;
    }

    private void readFully(byte[] bytes) throws IOException {
        int offset = 0;
        while (offset < bytes.length) {
            int count = input.read(bytes, offset, bytes.length - offset);
            if (count < 0) throw new IOException("Respons RouterOS terpotong.");
            offset += count;
        }
    }

    private static void readAttributes(List<String> sentence, Map<String, String> row) {
        for (String word : sentence) {
            if (!word.startsWith("=")) continue;
            int separator = word.indexOf('=', 1);
            if (separator > 1) row.put(word.substring(1, separator), word.substring(separator + 1));
        }
    }

    private static List<String> words(String... values) {
        List<String> words = new ArrayList<>();
        if (values != null) for (String value : values) words.add(value);
        return words;
    }

    private static boolean containsDone(List<List<String>> response) {
        for (List<String> sentence : response) if (!sentence.isEmpty() && "!done".equals(sentence.get(0))) return true;
        return false;
    }

    private static String findValue(List<List<String>> response, String name) {
        for (List<String> sentence : response) {
            for (String word : sentence) {
                String prefix = "=" + name + "=";
                if (word.startsWith(prefix)) return word.substring(prefix.length());
            }
        }
        return null;
    }

    private static String errorMessage(List<List<String>> response, String fallback) {
        for (List<String> sentence : response) {
            for (String word : sentence) {
                if (word.startsWith("=message=")) return word.substring("=message=".length());
            }
        }
        return fallback;
    }

    private static byte[] hexToBytes(String value) {
        if (value == null || value.length() % 2 != 0) return new byte[0];
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    private static String toHex(byte[] value) {
        StringBuilder result = new StringBuilder(value.length * 2);
        for (byte item : value) result.append(String.format(java.util.Locale.US, "%02x", item & 0xFF));
        return result.toString();
    }

    @Override
    public void close() {
        connected = false;
        try { socket.close(); } catch (IOException ignored) { }
    }
}
