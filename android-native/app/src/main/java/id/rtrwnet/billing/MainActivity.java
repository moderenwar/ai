package id.rtrwnet.billing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_IMPORT = 11;
    private static final int PICK_BACKUP = 12;
    private static final int CREATE_EXPORT = 13;
    private static final int PICK_PRESET = 14;

    private ApiClient api;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private LinearLayout page;
    private JSONArray customers = new JSONArray();
    private String screen = "Dashboard";
    private String serviceFilter = "ALL";
    private String customerStatusFilter = "ALL";
    private String customerSearch = "";
    private String profileService = "PPPOE";
    private String pendingExport = "";
    private String routerName = "";
    private boolean skipCustomerFetchOnce;

    interface ResultCallback {
        void done(JSONObject result);
    }

    interface FormCallback {
        void done(LinkedHashMap<String, String> values);
    }

    interface StringCallback {
        void done(String value);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        api = new ApiClient(this);
        getWindow().setStatusBarColor(Color.rgb(15, 23, 42));
        getWindow().setNavigationBarColor(Color.rgb(15, 23, 42));
        render();
        if (api.getBaseUrl().isEmpty()) {
            showServerDialog();
        } else {
            request("check_session", null, result -> {
                boolean connected = result.optBoolean("connected");
                setConnected(connected);
                JSONObject router = result.optJSONObject("router");
                routerName = router == null ? "" : router.optString("nama", router.optString("id", ""));
                render();
                if (connected) refreshCurrent();
            });
        }
    }

    @Override
    protected void onDestroy() {
        executor.shutdown();
        super.onDestroy();
    }

    private void request(String action, Map<String, String> fields, ResultCallback callback) {
        executor.execute(() -> {
            try {
                JSONObject response = fields == null ? api.get(action) : api.post(action, fields);
                runOnUiThread(() -> {
                    if (callback != null) callback.done(response);
                });
            } catch (Exception error) {
                runOnUiThread(() -> toast(error.getMessage() == null ? "Permintaan gagal." : error.getMessage()));
            }
        });
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.rgb(15, 23, 42));
        scroll.addView(outer);
        setContentView(scroll);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(14), dp(12), dp(10));
        header.setBackgroundColor(Color.rgb(30, 41, 59));
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView brand = text("RTRW-Net Billing", 18, Color.WHITE, true);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        Button server = smallButton("Server", Color.rgb(71, 85, 105), this::showServerDialog);
        header.addView(server);
        outer.addView(header);

        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(12), dp(14), dp(28));
        outer.addView(page);

        if (!isConnected()) {
            renderLogin();
            return;
        }

        TextView status = text("Router: " + (routerName.isEmpty() ? "Terhubung" : routerName), 13, Color.rgb(134, 239, 172), true);
        status.setPadding(dp(4), 0, 0, dp(9));
        page.addView(status);
        HorizontalScrollView navScroll = new HorizontalScrollView(this);
        navScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        String[] pages = {"Dashboard", "Pelanggan", "Voucher", "Profile", "Tagihan", "Jaringan"};
        for (String item : pages) {
            Button tab = smallButton(item, screen.equals(item) ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
                screen = item;
                render();
                refreshCurrent();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(42));
            lp.setMargins(0, 0, dp(7), 0);
            nav.addView(tab, lp);
        }
        navScroll.addView(nav);
        page.addView(navScroll);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(10), 0, dp(6));
        Button refresh = smallButton("Muat ulang", Color.rgb(30, 64, 175), this::refreshCurrent);
        Button logout = smallButton("Keluar router", Color.rgb(159, 18, 57), this::logout);
        actions.addView(refresh);
        LinearLayout.LayoutParams logoutLp = new LinearLayout.LayoutParams(-2, dp(40));
        logoutLp.setMargins(dp(8), 0, 0, 0);
        actions.addView(logout, logoutLp);
        page.addView(actions);

        switch (screen) {
            case "Pelanggan": renderCustomers(); break;
            case "Voucher": renderVouchers(); break;
            case "Profile": renderProfiles(); break;
            case "Tagihan": renderBilling(); break;
            case "Jaringan": renderNetwork(); break;
            default: renderDashboard();
        }
    }

    private boolean isConnected() {
        return getPreferences(MODE_PRIVATE).getBoolean("router_connected", false);
    }

    private void setConnected(boolean connected) {
        getPreferences(MODE_PRIVATE).edit().putBoolean("router_connected", connected).apply();
    }

    private void renderLogin() {
        cardTitle("Sambungkan ke MikroTik");
        addText("Masukkan alamat server web PHP yang menjalankan api.php, lalu kredensial RouterOS. Koneksi RouterOS dilakukan oleh backend yang sudah ada.");
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("Host / IP RouterOS", "127.0.0.1");
        fields.put("Username RouterOS", "admin");
        fields.put("Password RouterOS", "");
        addButton("Sambungkan", Color.rgb(37, 99, 235), () -> showForm("Login MikroTik", fields, values -> {
            LinkedHashMap<String, String> post = new LinkedHashMap<>();
            post.put("host", values.get("Host / IP RouterOS"));
            post.put("user", values.get("Username RouterOS"));
            post.put("pass", values.get("Password RouterOS"));
            request("login_router", post, result -> {
                JSONObject router = result.optJSONObject("router");
                routerName = router == null ? "MikroTik" : router.optString("nama", "MikroTik");
                setConnected(true);
                screen = "Dashboard";
                render();
                refreshCurrent();
                toast("Router berhasil dihubungkan.");
            });
        }));
        addButton("Atur alamat server aplikasi", Color.rgb(71, 85, 105), this::showServerDialog);
    }

    private void renderDashboard() {
        cardTitle("Dashboard & monitoring");
        TextView metrics = text("Menunggu data router…", 14, Color.WHITE, false);
        page.addView(metrics);
        request("dashboard_data", null, result -> {
            JSONObject data = result.optJSONObject("data");
            if (data == null) return;
            customers = data.optJSONArray("pelanggan") == null ? new JSONArray() : data.optJSONArray("pelanggan");
            metrics.setText("Total pelanggan  " + data.optInt("total_user") +
                    "\nAktif  " + data.optInt("aktif") + "     Terisolir  " + data.optInt("isolir") +
                    "\nPendapatan aktif  " + rupiah(data.optLong("pendapatan")));
            addText("Distribusi layanan: " + serviceCount("PPPOE") + " PPPoE · " + serviceCount("HOTSPOT") +
                    " Hotspot · " + serviceCount("IP_ISOLIR") + " Static IP · " + serviceCount("IP_BINDING") + " IP-Binding");
            JSONArray logs = data.optJSONArray("logs");
            if (logs != null && logs.length() > 0) {
                cardTitle("Log RouterOS terbaru");
                for (int i = 0; i < Math.min(logs.length(), 12); i++) {
                    JSONObject log = logs.optJSONObject(i);
                    if (log != null) addText(log.optString("waktu") + "  " + log.optString("aksi"));
                }
            }
            addButton("Sinkronisasi live router", Color.rgb(79, 70, 229), () ->
                    request("dashboard_data&force=1", null, ignored -> refreshCurrent()));
            addButton("Jalankan scheduler isolir", Color.rgb(180, 83, 9), () ->
                    confirm("Jalankan auto-isolir sekarang?", () -> request("run_scheduler", map(), result2 ->
                            toast(result2.optString("message", "Scheduler selesai.")))));
        });
    }

    private int serviceCount(String service) {
        int count = 0;
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.optJSONObject(i);
            if (customer != null && service.equalsIgnoreCase(customer.optString("tipe_layanan"))) count++;
        }
        return count;
    }

    private void renderCustomers() {
        cardTitle("Pelanggan");
        addText("Daftar akun pelanggan, status isolir, impor/ekspor CSV, dan operasi RouterOS.");
        addButton("Tambah pelanggan", Color.rgb(37, 99, 235), () -> editCustomer(null));
        addButton("Impor CSV", Color.rgb(71, 85, 105), () -> pickFile(PICK_IMPORT, "text/*"));
        addButton("Ekspor CSV", Color.rgb(5, 120, 87), this::exportCustomers);
        addButton("Cari pelanggan" + (customerSearch.isEmpty() ? "" : ": " + customerSearch), Color.rgb(71, 85, 105), () ->
                showForm("Cari username / nama / WhatsApp", map("query", customerSearch), values -> {
                    customerSearch = values.get("query");
                    render();
                }));
        addButton("Semua layanan", serviceFilter.equals("ALL") ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
            serviceFilter = "ALL"; render(); renderCustomerRows();
        });
        for (String service : new String[]{"PPPOE", "HOTSPOT", "IP_ISOLIR", "IP_BINDING"}) {
            addButton(service, serviceFilter.equals(service) ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
                serviceFilter = service; render(); renderCustomerRows();
            });
        }
        for (String status : new String[]{"ALL", "Aktif", "Isolir"}) {
            addButton("Status " + ("ALL".equals(status) ? "semua" : status),
                    customerStatusFilter.equals(status) ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
                        customerStatusFilter = status; render(); renderCustomerRows();
                    });
        }
        renderCustomerRows();
        if (skipCustomerFetchOnce) {
            skipCustomerFetchOnce = false;
        } else {
            request("dashboard_data", null, result -> {
                JSONObject data = result.optJSONObject("data");
                if (data != null) {
                    customers = data.optJSONArray("pelanggan") == null ? new JSONArray() : data.optJSONArray("pelanggan");
                    skipCustomerFetchOnce = true;
                    render();
                }
            });
        }
    }

    private void renderCustomerRows() {
        if (page == null) return;
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.optJSONObject(i);
            if (customer == null) continue;
            String service = customer.optString("tipe_layanan");
            if (!"ALL".equals(serviceFilter) && !serviceFilter.equals(service)) continue;
            if (!"ALL".equals(customerStatusFilter) && !customerStatusFilter.equals(customer.optString("status"))) continue;
            String username = customer.optString("username");
            String searchable = (username + " " + customer.optString("nama") + " " +
                    customer.optString("whatsapp")).toLowerCase(Locale.ROOT);
            if (!customerSearch.isEmpty() && !searchable.contains(customerSearch.toLowerCase(Locale.ROOT))) continue;
            String status = customer.optString("status");
            String details = customer.optString("nama") + " · " + service + " · " + status +
                    "\n" + customer.optString("profile") + " · " + customer.optString("rate_limit") +
                    " · Tempo: " + customer.optString("jatuh_tempo") +
                    "\nTarif: " + rupiah(customer.optLong("harga")) + " · WA: " + customer.optString("whatsapp");
            LinearLayout card = card(username, details);
            addInlineButton(card, status.equals("Aktif") ? "Isolir" : "Aktifkan", Color.rgb(180, 83, 9), () ->
                    confirm("Ubah status " + username + "?", () -> request("toggle_isolir",
                            map("username", username, "tipe_layanan", service), result -> refreshCurrent())));
            addInlineButton(card, "Edit", Color.rgb(37, 99, 235), () -> editCustomer(customer));
            addInlineButton(card, "Bayar", Color.rgb(5, 120, 87), () ->
                    confirm("Konfirmasi pembayaran " + username + " dan perpanjang tempo 30 hari?", () ->
                            request("confirm_payment", map("username", username), result -> refreshCurrent())));
            addInlineButton(card, "WhatsApp", Color.rgb(22, 101, 52), () -> sendReminder(customer));
            addInlineButton(card, "Hapus", Color.rgb(159, 18, 57), () ->
                    confirm("Hapus akun " + username + " dari MikroTik?", () -> request("delete_user",
                            map("username", username, "tipe_layanan", service), result -> refreshCurrent())));
        }
    }

    private void editCustomer(JSONObject existing) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        put(values, "username", existing, "");
        put(values, "nama", existing, "");
        put(values, "tipe_layanan", existing, "PPPOE");
        put(values, "password", existing, "");
        put(values, "profile", existing, "default");
        put(values, "rate_limit", existing, "2M/10M");
        put(values, "status", existing, "Aktif");
        put(values, "remote_ip", existing, "");
        put(values, "ip_target", existing, "");
        put(values, "mac_address", existing, "");
        put(values, "alamat", existing, "");
        put(values, "whatsapp", existing, "");
        put(values, "paket", existing, "");
        put(values, "harga", existing, "0");
        put(values, "jatuh_tempo", existing, "");
        put(values, "komentar_lama", existing, "");
        showForm(existing == null ? "Tambah pelanggan" : "Edit pelanggan", values, form -> {
            LinkedHashMap<String, String> post = new LinkedHashMap<>();
            for (Map.Entry<String, String> field : form.entrySet()) post.put(field.getKey(), field.getValue());
            request("save_user", post, result -> {
                toast(result.optString("message", "Pelanggan disimpan."));
                refreshCurrent();
            });
        });
    }

    private void renderVouchers() {
        cardTitle("Voucher Hotspot");
        addButton("Buat voucher", Color.rgb(217, 119, 6), this::generateVouchers);
        addButton("Ekspor voucher CSV", Color.rgb(5, 120, 87), this::exportVouchers);
        request("get_vouchers", null, result -> {
            JSONArray vouchers = result.optJSONArray("data");
            if (vouchers == null || vouchers.length() == 0) {
                addText("Belum ada voucher.");
                return;
            }
            Map<String, Integer> batches = new LinkedHashMap<>();
            for (int i = 0; i < vouchers.length(); i++) {
                JSONObject voucher = vouchers.optJSONObject(i);
                if (voucher == null) continue;
                String batch = voucher.optString("batch_id", "VCH-DEFAULT");
                batches.put(batch, batches.containsKey(batch) ? batches.get(batch) + 1 : 1);
                String user = voucher.optString("username");
                LinearLayout card = card(user, "Batch " + batch + " · " + voucher.optString("profile") +
                        " · Terpakai " + voucher.optString("uptime_used") + " · Sisa info limit " + voucher.optString("time_limit"));
                addInlineButton(card, "Tambah waktu", Color.rgb(37, 99, 235), () -> showForm("Tambah uptime voucher",
                        map("username", user, "extra_time", "1h"), form ->
                                request("add_voucher_uptime", form, response -> refreshCurrent())));
                addInlineButton(card, "Hapus", Color.rgb(159, 18, 57), () -> confirm("Hapus voucher " + user + "?", () ->
                        request("delete_voucher_single", map("username", user), response -> refreshCurrent())));
            }
            cardTitle("Hapus batch");
            for (Map.Entry<String, Integer> batch : batches.entrySet()) {
                addButton(batch.getKey() + " (" + batch.getValue() + ")", Color.rgb(159, 18, 57), () ->
                        confirm("Hapus semua voucher dari batch " + batch.getKey() + "?", () ->
                                request("delete_voucher_batch", map("batch_id", batch.getKey()), response -> refreshCurrent())));
            }
        });
    }

    private void generateVouchers() {
        LinkedHashMap<String, String> fields = map("qty", "10", "char_len", "6", "prefix", "",
                "custom_batch", "", "mode", "same", "profile", "default", "time_limit", "",
                "harga", "5000", "char_type", "mix");
        showForm("Generator voucher Hotspot", fields, values -> request("generate_vouchers", values, result -> {
            JSONArray vouchers = result.optJSONArray("vouchers");
            StringBuilder output = new StringBuilder(result.optString("message"));
            if (vouchers != null) {
                for (int i = 0; i < vouchers.length(); i++) {
                    JSONObject item = vouchers.optJSONObject(i);
                    if (item != null) output.append("\n").append(item.optString("username")).append(" / ").append(item.optString("password"));
                }
            }
            new AlertDialog.Builder(this).setTitle("Voucher dibuat").setMessage(output.toString()).setPositiveButton("OK", null).show();
            refreshCurrent();
        }));
    }

    private void renderProfiles() {
        cardTitle("Profile bandwidth");
        addText("Profile dibaca langsung dari RouterOS. Profile default bawaan tidak dapat diubah atau dihapus.");
        addButton("PPPoE", profileService.equals("PPPOE") ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
            profileService = "PPPOE"; render(); refreshCurrent();
        });
        addButton("Hotspot", profileService.equals("HOTSPOT") ? Color.rgb(37, 99, 235) : Color.rgb(51, 65, 85), () -> {
            profileService = "HOTSPOT"; render(); refreshCurrent();
        });
        addButton("Tambah profile", Color.rgb(79, 70, 229), () -> editProfile(null));
        request("list_profiles&service=" + profileService, null, result -> {
            JSONArray profiles = result.optJSONArray("profiles");
            if (profiles == null) return;
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.optJSONObject(i);
                if (profile == null) continue;
                String id = profile.optString("id");
                String name = profile.optString("name");
                LinearLayout card = card(name, "Bandwidth " + profile.optString("rate_limit", "-") +
                        "\nTimeout " + profile.optString("session_timeout", "-") +
                        " · Shared users " + profile.optString("shared_users", "-"));
                addInlineButton(card, "Edit", Color.rgb(37, 99, 235), () -> editProfile(profile));
                if (!"default".equals(name)) addInlineButton(card, "Hapus", Color.rgb(159, 18, 57), () ->
                        confirm("Hapus profile " + name + "?", () -> request("delete_profile",
                                map("service", profileService, "profile_id", id), response -> refreshCurrent())));
            }
        });
    }

    private void editProfile(JSONObject profile) {
        showForm(profile == null ? "Tambah profile" : "Edit profile", map("service", profileService,
                        "name", profile == null ? "" : profile.optString("name"),
                        "rate_limit", profile == null ? "2M/10M" : profile.optString("rate_limit"),
                        "profile_id", profile == null ? "" : profile.optString("id")),
                values -> request("save_profile", values, response -> refreshCurrent()));
    }

    private void renderBilling() {
        cardTitle("Tagihan & pembayaran");
        addButton("Cari pelanggan / portal pembayaran", Color.rgb(37, 99, 235), () ->
                showForm("Cari ID pelanggan / WhatsApp", map("query", ""), fields ->
                        request("client_cek", fields, result -> {
                            JSONObject customer = result.optJSONObject("pelanggan");
                            if (customer != null) showCustomerPortal(customer);
                        })));
        addButton("Daftar tagihan pelanggan", Color.rgb(79, 70, 229), this::showBillingCustomers);
        addButton("Riwayat pembayaran & laporan", Color.rgb(5, 120, 87), () -> showOperations("payments"));
        addButton("Ekspor laporan pembayaran CSV", Color.rgb(5, 120, 87), this::exportPayments);
        addButton("Tiket gangguan", Color.rgb(217, 119, 6), () -> showOperations("tickets"));
        addButton("Riwayat perubahan (audit)", Color.rgb(71, 85, 105), () -> showOperations("audit"));
        addButton("Buat tiket gangguan", Color.rgb(79, 70, 229), this::createTicket);
    }

    private void showCustomerPortal(JSONObject customer) {
        String username = customer.optString("username");
        String summary = "Pelanggan: " + customer.optString("nama") + "\nID: " + username +
                "\nStatus: " + customer.optString("status") + "\nTempo: " + customer.optString("jatuh_tempo") +
                "\nTagihan: " + rupiah(customer.optLong("harga"));
        new AlertDialog.Builder(this).setTitle("Portal pelanggan").setMessage(summary)
                .setPositiveButton("Konfirmasi bayar", (dialog, which) -> confirm("Konfirmasi pembayaran dan perpanjang 30 hari?", () ->
                        request("confirm_payment", map("username", username), result -> toast(result.optString("message")))))
                .setNegativeButton("Tutup", null).show();
    }

    private void showBillingCustomers() {
        render();
        request("dashboard_data", null, result -> {
            JSONObject data = result.optJSONObject("data");
            JSONArray rows = data == null ? null : data.optJSONArray("pelanggan");
            cardTitle("Daftar jatuh tempo & pembayaran");
            if (rows == null || rows.length() == 0) {
                addText("Belum ada data pelanggan.");
                return;
            }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject customer = rows.optJSONObject(i);
                if (customer == null || customer.optString("jatuh_tempo").isEmpty()) continue;
                String username = customer.optString("username");
                LinearLayout item = card(username, customer.optString("nama") + " · " +
                        customer.optString("tipe_layanan") + " · " + customer.optString("status") +
                        "\nTempo: " + customer.optString("jatuh_tempo") +
                        " · Tagihan: " + rupiah(customer.optLong("harga")));
                addInlineButton(item, "Konfirmasi bayar", Color.rgb(5, 120, 87), () ->
                        confirm("Konfirmasi pembayaran " + username + " dan perpanjang 30 hari?", () ->
                                request("confirm_payment", map("username", username),
                                        response -> {
                                            toast(response.optString("message"));
                                            showBillingCustomers();
                                        })));
                addInlineButton(item, "WhatsApp", Color.rgb(22, 101, 52), () -> sendReminder(customer));
            }
        });
    }

    private void showOperations(String section) {
        render();
        request("get_operations", null, result -> {
            JSONArray rows = result.optJSONArray(section);
            StringBuilder text = new StringBuilder();
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    if ("payments".equals(section)) {
                        text.append(row.optString("at")).append(" · ").append(row.optString("username"))
                                .append(" · ").append(rupiah(row.optLong("amount")))
                                .append(" · tempo ").append(row.optString("new_due_date")).append('\n');
                    } else if ("audit".equals(section)) {
                        text.append(row.optString("at")).append(" · ").append(row.optString("action"))
                                .append(" · ").append(row.optString("actor")).append('\n');
                    } else {
                        text.append(row.optString("id")).append(" · ").append(row.optString("subject"))
                                .append(" · ").append(row.optString("status")).append(" · ")
                                .append(row.optString("username")).append('\n')
                                .append(row.optString("description")).append('\n');
                        if (!"Resolved".equals(row.optString("status"))) {
                            String id = row.optString("id");
                            addButton("Perbarui tiket " + id, Color.rgb(37, 99, 235), () ->
                                    showForm("Perbarui tiket", map("id", id, "status", row.optString("status"),
                                            "assignee", row.optString("assignee")), fields ->
                                            request("update_ticket", fields, response -> showOperations("tickets"))));
                        }
                    }
                }
            }
            if ("payments".equals(section)) {
                JSONObject summary = result.optJSONObject("payment_summary");
                if (summary != null) text.insert(0, "Jumlah " + summary.optInt("count") + " · Total " +
                        rupiah(summary.optLong("total")) + "\n\n");
            }
            cardTitle("Data: " + section);
            addText(text.length() == 0 ? "Belum ada data." : text.toString());
        });
    }

    private void createTicket() {
        showForm("Buat tiket gangguan", map("username", "", "subject", "", "description", "", "priority", "normal"),
                fields -> request("create_ticket", fields, result -> toast(result.optString("message"))));
    }

    private void renderNetwork() {
        cardTitle("Jaringan & pengaturan");
        addButton("Tes koneksi router", Color.rgb(37, 99, 235), () -> request("ping_router", null, result ->
                addText("Router " + result.optString("router") + " · " + result.optString("host") +
                        " · Uptime " + result.optString("uptime") + " · CPU " + result.optString("cpu_load") + "%")));
        addButton("Kesehatan router / interface / sesi aktif / DHCP", Color.rgb(37, 99, 235), this::loadNetworkHealth);
        addButton("Pengaturan isolir & waktu", Color.rgb(79, 70, 229), this::editSettings);
        addButton("Editor preset halaman router", Color.rgb(217, 119, 6), this::editPreset);
        addButton("Unggah preset HTML / JSON", Color.rgb(71, 85, 105), () -> pickFile(PICK_PRESET, "*/*"));
        addButton("Ekspor preset HTML / JSON", Color.rgb(71, 85, 105), this::exportPreset);
        addButton("Ekspor backup operasional", Color.rgb(5, 120, 87), this::exportBackup);
        addButton("Pulihkan backup", Color.rgb(71, 85, 105), () -> pickFile(PICK_BACKUP, "application/json"));
        addButton("Jalankan auto-isolir sekarang", Color.rgb(180, 83, 9), () ->
                confirm("Jalankan scheduler isolir pada semua pelanggan yang jatuh tempo?", () ->
                        request("run_scheduler", map(), result -> toast(result.optString("message")))));
    }

    private void loadNetworkHealth() {
        render();
        request("get_network_health", null, result -> {
            cardTitle("Status sistem");
            JSONObject resource = result.optJSONObject("resource");
            if (resource != null) addText("Versi RouterOS: " + resource.optString("version") +
                    " · Uptime: " + resource.optString("uptime") +
                    " · CPU: " + resource.optString("cpu-load") + "% · Memori bebas: " + resource.optString("free-memory"));
            JSONArray interfaces = result.optJSONArray("interfaces");
            if (interfaces != null) {
                cardTitle("Interface");
                for (int i = 0; i < interfaces.length(); i++) {
                    JSONObject item = interfaces.optJSONObject(i);
                    if (item == null) continue;
                    String name = item.optString("name");
                    boolean disabled = "true".equals(item.optString("disabled"));
                    addButton(name + " · " + (disabled ? "Disabled" : "Enabled") + " (tekan untuk ubah)",
                            disabled ? Color.rgb(71, 85, 105) : Color.rgb(5, 120, 87), () ->
                                    confirm((disabled ? "Aktifkan " : "Nonaktifkan ") + name + "?", () ->
                                            request("set_interface_status", map("name", name, "disabled", disabled ? "no" : "yes"),
                                                    response -> loadNetworkHealth())));
                }
            }
            JSONArray active = result.optJSONArray("active_connections");
            if (active != null) {
                cardTitle("Sesi aktif");
                for (int i = 0; i < active.length(); i++) {
                    JSONObject item = active.optJSONObject(i);
                    if (item == null) continue;
                    String user = item.optString("name");
                    String service = item.optString("service", "PPPOE");
                    addButton(user + " · " + service + " · " + item.optString("address") + " (putuskan)",
                            Color.rgb(159, 18, 57), () -> confirm("Putuskan sesi " + user + "?", () ->
                                    request("kick_active", map("username", user, "service", service), response -> loadNetworkHealth())));
                }
            }
            JSONArray leases = result.optJSONArray("dhcp_leases");
            cardTitle("DHCP leases (" + (leases == null ? 0 : leases.length()) + ")");
            if (leases != null) for (int i = 0; i < leases.length(); i++) {
                JSONObject item = leases.optJSONObject(i);
                if (item != null) addText(item.optString("address") + " · " + item.optString("mac-address") +
                        " · " + item.optString("host-name") + " · " + item.optString("status"));
            }
        });
    }

    private void editSettings() {
        request("get_settings", null, result -> {
            JSONObject settings = result.optJSONObject("settings");
            if (settings == null) return;
            showForm("Pengaturan sistem (DROP / PROXY, auto / manual)", map(
                    "isolir_mode", settings.optString("isolir_mode", "DROP"),
                    "proxy_port", settings.optString("proxy_port", "8080"),
                    "landing_http_port", settings.optString("landing_http_port", "80"),
                    "time_mode", settings.optString("time_mode", "auto"),
                    "manual_time_diff", settings.optString("manual_time_diff", "0")),
                    values -> request("save_settings", values, response -> toast(response.optString("message"))));
        });
    }

    private void editPreset() {
        showForm("Pilih preset yang diedit", map("type", "proxy atau voucher"), choice -> {
            String type = choice.get("type").trim().toLowerCase(Locale.ROOT);
            if (!type.equals("proxy") && !type.equals("voucher")) {
                toast("Tipe harus proxy atau voucher.");
                return;
            }
            request("get_presets", null, result -> {
                String html = result.optString(type + "_preset", "");
                showLongTextForm(type.equals("proxy") ? "Preset isolir PROXY" : "Preset login voucher",
                        html, edited -> showPresetActions(type, edited));
            });
        });
    }

    private void showPresetActions(String type, String html) {
        new AlertDialog.Builder(this).setTitle("Simpan / terapkan preset")
                .setMessage(type.equals("voucher") ? "Pilih simpan HTML atau terapkan ke direktori Hotspot MikroTik." :
                        "Pilih simpan preset atau aktifkan mode redirect PROXY. Web Proxy RouterOS tidak menyajikan HTML kustom secara langsung.")
                .setPositiveButton("Simpan", (d, w) -> request("save_presets", map("type", type, "html", html),
                        result -> toast(result.optString("message"))))
                .setNeutralButton("Terapkan", (d, w) -> request("apply_preset", map("type", type, "html", html),
                        result -> toast(result.optString("message"))))
                .setNegativeButton("Pratinjau", (d, w) -> showPresetPreview(html)).show();
    }

    private void showPresetPreview(String html) {
        LinearLayout previewLayout = new LinearLayout(this);
        previewLayout.setOrientation(LinearLayout.VERTICAL);
        TextView notice = text("Pratinjau terisolasi: JavaScript, akses berkas, dan permintaan jaringan dinonaktifkan.",
                12, Color.rgb(71, 85, 105), false);
        notice.setPadding(dp(12), dp(8), dp(12), dp(8));
        previewLayout.addView(notice);
        WebView preview = new WebView(this);
        WebSettings settings = preview.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        preview.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
        });
        preview.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null);
        previewLayout.addView(preview, new LinearLayout.LayoutParams(-1, dp(440)));
        new AlertDialog.Builder(this).setTitle("Pratinjau preset HTML")
                .setView(previewLayout).setPositiveButton("Tutup", null).show();
    }

    private void exportBackup() {
        request("export_backup", null, result -> {
            JSONObject backup = result.optJSONObject("backup");
            if (backup != null) saveDocument("backup-rtrw.json", "application/json", backup.toString());
        });
    }

    private void exportCustomers() {
        StringBuilder csv = new StringBuilder("\uFEFFUsername;Nama;Tipe layanan;Profile;Bandwidth;Alamat;WhatsApp;Paket;Tarif;Jatuh tempo;Remote IP;IP target;MAC\r\n");
        String[] fields = {"username", "nama", "tipe_layanan", "profile", "rate_limit", "alamat", "whatsapp",
                "paket", "harga", "jatuh_tempo", "remote_ip", "ip_target", "mac_address"};
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.optJSONObject(i);
            if (customer == null) continue;
            for (int j = 0; j < fields.length; j++) {
                if (j > 0) csv.append(';');
                csv.append(csvCell(customer.optString(fields[j])));
            }
            csv.append("\r\n");
        }
        saveDocument("pelanggan-rtrw.csv", "text/csv", csv.toString());
    }

    private void exportPayments() {
        request("get_operations", null, result -> {
            JSONArray rows = result.optJSONArray("payments");
            StringBuilder csv = new StringBuilder("\uFEFFWaktu;Username;Layanan;Jumlah;Metode;Jatuh tempo baru\r\n");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject item = rows.optJSONObject(i);
                    if (item == null) continue;
                    String[] fields = {item.optString("at"), item.optString("username"), item.optString("service"),
                            String.valueOf(item.optLong("amount")), item.optString("method"), item.optString("new_due_date")};
                    for (int field = 0; field < fields.length; field++) {
                        if (field > 0) csv.append(';');
                        csv.append(csvCell(fields[field]));
                    }
                    csv.append("\r\n");
                }
            }
            saveDocument("laporan-pembayaran-rtrw.csv", "text/csv", csv.toString());
        });
    }

    private void exportVouchers() {
        request("get_vouchers", null, result -> {
            JSONArray rows = result.optJSONArray("data");
            StringBuilder csv = new StringBuilder("\uFEFFBatch;Username;Password;Profile;Limit waktu;Waktu terpakai;Harga\r\n");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject voucher = rows.optJSONObject(i);
                    if (voucher == null) continue;
                    String[] fields = {voucher.optString("batch_id"), voucher.optString("username"),
                            voucher.optString("password"), voucher.optString("profile"), voucher.optString("time_limit"),
                            voucher.optString("uptime_used"), String.valueOf(voucher.optLong("harga"))};
                    for (int field = 0; field < fields.length; field++) {
                        if (field > 0) csv.append(';');
                        csv.append(csvCell(fields[field]));
                    }
                    csv.append("\r\n");
                }
            }
            saveDocument("voucher-rtrw.csv", "text/csv", csv.toString());
        });
    }

    private void exportPreset() {
        request("get_presets", null, result -> {
            String[] types = {"proxy", "voucher"};
            new AlertDialog.Builder(this).setTitle("Pilih preset")
                    .setItems(new String[]{"Isolir PROXY", "Login voucher"}, (dialog, which) -> {
                        String type = types[which];
                        String html = result.optString(type + "_preset", "");
                        new AlertDialog.Builder(this).setTitle("Format ekspor")
                                .setItems(new String[]{"HTML", "JSON"}, (d, format) -> {
                                    if (format == 0) {
                                        saveDocument("rtrw-" + type + "-preset.html", "text/html", html);
                                    } else {
                                        saveDocument("rtrw-" + type + "-preset.json", "application/json",
                                                new JSONObject(map("type", type, "html", html)).toString());
                                    }
                                }).show();
                    }).show();
        });
    }

    private void saveDocument(String filename, String mime, String content) {
        pendingExport = content;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(intent, CREATE_EXPORT);
    }

    private void pickFile(int requestCode, String mime) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == CREATE_EXPORT) {
            try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                if (output == null) throw new IllegalStateException("File tidak dapat dibuka untuk ditulis.");
                output.write(pendingExport.getBytes(StandardCharsets.UTF_8));
                pendingExport = "";
                toast("File berhasil disimpan.");
            } catch (Exception error) {
                toast("Gagal menyimpan file: " + error.getMessage());
            }
            return;
        }
        try {
            String content = readUri(uri);
            if (requestCode == PICK_BACKUP) {
                confirm("Pulihkan setelan, preset, tiket, pembayaran, dan audit dari backup? Data operasional saat ini akan diganti; RouterOS dan kredensial tidak diubah.",
                        () -> request("restore_backup", map("backup", content), result -> toast(result.optString("message"))));
            } else if (requestCode == PICK_IMPORT) {
                importCustomers(content);
            } else if (requestCode == PICK_PRESET) {
                importPreset(content);
            }
        } catch (Exception error) {
            toast("Gagal membaca file: " + error.getMessage());
        }
    }

    private void importPreset(String content) throws JSONException {
        String trimmed = content.trim();
        if (trimmed.startsWith("{")) {
            JSONObject imported = new JSONObject(trimmed);
            if (imported.has("html")) {
                String type = imported.optString("type", "proxy");
                if (!Arrays.asList("proxy", "voucher").contains(type)) {
                    throw new IllegalArgumentException("Tipe preset JSON harus proxy atau voucher.");
                }
                showPresetActions(type, imported.optString("html", ""));
                return;
            }
            boolean found = false;
            for (String type : new String[]{"proxy", "voucher"}) {
                if (imported.has(type) && imported.opt(type) instanceof String) {
                    found = true;
                    request("save_presets", map("type", type, "html", imported.optString(type)),
                            result -> toast(result.optString("message")));
                }
            }
            if (!found) throw new IllegalArgumentException("JSON harus berisi html dan type, atau properti proxy/voucher.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Simpan preset HTML")
                .setItems(new String[]{"Isolir PROXY", "Login voucher"}, (dialog, which) ->
                        request("save_presets", map("type", which == 0 ? "proxy" : "voucher", "html", content),
                                result -> toast(result.optString("message"))))
                .show();
    }

    private void importCustomers(String content) throws Exception {
        if (content.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) {
            throw new IllegalArgumentException("File CSV maksimal 1 MB.");
        }
        List<LinkedHashMap<String, String>> rows = parseCsv(content);
        if (rows.size() > 200) throw new IllegalArgumentException("Impor dibatasi maksimal 200 baris.");
        if (rows.isEmpty()) throw new IllegalArgumentException("CSV tidak berisi akun pelanggan.");
        StringBuilder preview = new StringBuilder();
        for (int i = 0; i < Math.min(5, rows.size()); i++) {
            LinkedHashMap<String, String> row = rows.get(i);
            preview.append(row.get("username")).append(" · ").append(row.get("tipe_layanan"))
                    .append(" · ").append(row.get("nama")).append('\n');
        }
        new AlertDialog.Builder(this).setTitle("Pratinjau impor: " + rows.size() + " baris")
                .setMessage(preview + (rows.size() > 5 ? "…\n" : "") + "Baris yang berhasil sebelum kegagalan tidak dibatalkan.")
                .setPositiveButton("Impor", (dialog, which) -> {
                    executor.execute(() -> {
                        int succeeded = 0;
                        List<String> failures = new ArrayList<>();
                        for (LinkedHashMap<String, String> row : rows) {
                            try {
                                api.post("save_user", row);
                                succeeded++;
                            } catch (Exception error) {
                                failures.add(row.get("username") + ": " + error.getMessage());
                            }
                        }
                        final String summary = "Berhasil: " + succeeded + "/" + rows.size() +
                                (failures.isEmpty() ? "" : "\nGagal:\n" + join(failures, "\n"));
                        runOnUiThread(() -> {
                            new AlertDialog.Builder(this).setTitle("Impor selesai").setMessage(summary)
                                    .setPositiveButton("OK", null).show();
                            refreshCurrent();
                        });
                    });
                }).setNegativeButton("Batal", null).show();
    }

    private List<LinkedHashMap<String, String>> parseCsv(String text) {
        String clean = text.replace("\uFEFF", "");
        String firstLine = clean.split("\\r?\\n", 2)[0];
        int semicolons = 0;
        int commas = 0;
        boolean inHeaderQuote = false;
        for (int i = 0; i < firstLine.length(); i++) {
            char character = firstLine.charAt(i);
            if (character == '"' && i + 1 < firstLine.length() && firstLine.charAt(i + 1) == '"') {
                i++;
            } else if (character == '"') {
                inHeaderQuote = !inHeaderQuote;
            } else if (!inHeaderQuote && character == ';') {
                semicolons++;
            } else if (!inHeaderQuote && character == ',') {
                commas++;
            }
        }
        char delimiter = semicolons > commas ? ';' : ',';
        List<List<String>> records = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < clean.length() && clean.charAt(i + 1) == '"') {
                    cell.append('"'); i++;
                } else if (c == '"') quoted = false;
                else cell.append(c);
            } else if (c == '"' && cell.length() == 0) quoted = true;
            else if (c == delimiter) { row.add(cell.toString().trim()); cell.setLength(0); }
            else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < clean.length() && clean.charAt(i + 1) == '\n') i++;
                row.add(cell.toString().trim()); cell.setLength(0);
                if (!row.isEmpty()) records.add(row);
                row = new ArrayList<>();
            } else cell.append(c);
        }
        row.add(cell.toString().trim());
        if (!row.isEmpty()) records.add(row);
        if (records.isEmpty()) throw new IllegalArgumentException("CSV kosong.");
        List<String> headers = new ArrayList<>();
        for (String header : records.remove(0)) headers.add(header.toLowerCase(Locale.ROOT).replaceAll("[\\s_-]+", ""));
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        aliases.put("username", Arrays.asList("username", "user", "idpelanggan"));
        aliases.put("nama", Arrays.asList("nama", "namalengkap"));
        aliases.put("tipe_layanan", Arrays.asList("tipelayanan", "tipe"));
        aliases.put("password", Arrays.asList("password", "sandi"));
        aliases.put("profile", Arrays.asList("profile", "profil"));
        aliases.put("rate_limit", Arrays.asList("bandwidth", "ratelimit"));
        aliases.put("alamat", Arrays.asList("alamat", "lokasi"));
        aliases.put("whatsapp", Arrays.asList("whatsapp", "wa", "nomorwa"));
        aliases.put("paket", Arrays.asList("paket", "layanan"));
        aliases.put("harga", Arrays.asList("harga", "tarif"));
        aliases.put("jatuh_tempo", Arrays.asList("jatuhtempo", "tempo"));
        aliases.put("remote_ip", Arrays.asList("remoteip"));
        aliases.put("ip_target", Arrays.asList("iptarget", "ip"));
        aliases.put("mac_address", Arrays.asList("mac", "macaddress"));
        Map<String, Integer> indexes = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> field : aliases.entrySet()) {
            int headerIndex = -1;
            for (String alias : field.getValue()) {
                headerIndex = headers.indexOf(alias);
                if (headerIndex >= 0) break;
            }
            indexes.put(field.getKey(), headerIndex);
        }
        if (indexes.get("username") < 0) throw new IllegalArgumentException("Header wajib: username.");
        List<LinkedHashMap<String, String>> result = new ArrayList<>();
        Set<String> importedUsernames = new HashSet<>();
        Set<String> existingUsernames = new HashSet<>();
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.optJSONObject(i);
            if (customer != null) existingUsernames.add(customer.optString("username").toLowerCase(Locale.ROOT));
        }
        for (List<String> values : records) {
            LinkedHashMap<String, String> item = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> index : indexes.entrySet()) {
                int at = index.getValue();
                item.put(index.getKey(), at >= 0 && at < values.size() ? values.get(at) : "");
            }
            if (item.get("username").isEmpty()) continue;
            String normalizedUsername = item.get("username").toLowerCase(Locale.ROOT);
            if (!importedUsernames.add(normalizedUsername)) {
                throw new IllegalArgumentException("Username " + item.get("username") + " duplikat di dalam CSV.");
            }
            if (existingUsernames.contains(normalizedUsername)) {
                throw new IllegalArgumentException("Username " + item.get("username") + " sudah ada di router.");
            }
            if (item.get("tipe_layanan").isEmpty()) item.put("tipe_layanan", "PPPOE");
            item.put("tipe_layanan", item.get("tipe_layanan").toUpperCase(Locale.ROOT));
            if (item.get("profile").isEmpty()) item.put("profile", "default");
            if (item.get("rate_limit").isEmpty()) item.put("rate_limit", "2M/10M");
            if (item.get("harga").isEmpty()) item.put("harga", "0");
            item.put("status", "Aktif");
            if (!Arrays.asList("PPPOE", "HOTSPOT", "IP_ISOLIR", "IP_BINDING").contains(item.get("tipe_layanan"))) {
                throw new IllegalArgumentException("Tipe layanan tidak valid untuk " + item.get("username"));
            }
            if (Arrays.asList("PPPOE", "HOTSPOT").contains(item.get("tipe_layanan")) && item.get("password").isEmpty()) {
                throw new IllegalArgumentException("Password wajib untuk " + item.get("tipe_layanan") + " " + item.get("username"));
            }
            result.add(item);
        }
        return result;
    }

    private void showServerDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("https://server.example/app");
        input.setText(api.getBaseUrl());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("Alamat server PHP")
                .setMessage("Masukkan URL direktori aplikasi yang berisi api.php, bukan alamat MikroTik. Contoh: http://192.168.1.10/rtrw")
                .setView(input)
                .setPositiveButton("Simpan & sambungkan", (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    if (!value.startsWith("http://") && !value.startsWith("https://")) value = "http://" + value;
                    api.setBaseUrl(value);
                    setConnected(false);
                    request("check_session", null, result -> {
                        boolean connected = result.optBoolean("connected");
                        setConnected(connected);
                        JSONObject router = result.optJSONObject("router");
                        routerName = router == null ? "" : router.optString("nama", router.optString("id", ""));
                        render();
                        if (connected) refreshCurrent();
                    });
                }).setNegativeButton("Batal", null).show();
    }

    private void logout() {
        confirm("Keluar dari sesi router?", () -> request("logout_router", map(), result -> {
            setConnected(false);
            routerName = "";
            render();
        }));
    }

    private void refreshCurrent() {
        if (!isConnected()) return;
        switch (screen) {
            case "Dashboard": render(); break;
            case "Pelanggan": render(); break;
            case "Voucher": render(); break;
            case "Profile": render(); break;
            case "Tagihan": render(); break;
            case "Jaringan": render(); break;
            default: render();
        }
    }

    private void sendReminder(JSONObject customer) {
        String phone = customer.optString("whatsapp").replaceAll("[^0-9]", "");
        if (phone.startsWith("0")) phone = "62" + phone.substring(1);
        if (phone.isEmpty()) {
            toast("Nomor WhatsApp belum terdaftar.");
            return;
        }
        String message = "Yth. Bpk/Ibu " + customer.optString("nama") +
                (customer.optString("alamat").isEmpty() ? "" : "\nAlamat: " + customer.optString("alamat")) +
                "\n\nKami dari layanan RTRW-Net menginformasikan bahwa akses internet Anda sementara dibatasi karena tagihan belum dibayar." +
                "\n\nRincian tagihan:\nPaket: " + customer.optString("paket") +
                "\nTanggal tempo: " + customer.optString("jatuh_tempo") +
                "\nTotal pembayaran: " + rupiah(customer.optLong("harga")) +
                "\n\nMohon segera melakukan pelunasan agar koneksi dapat diaktifkan kembali. Jika sudah membayar atau membutuhkan bantuan, silakan hubungi pengelola. Terima kasih.";
        try {
            String url = "https://api.whatsapp.com/send?phone=" + phone + "&text=" +
                    URLEncoder.encode(message, "UTF-8");
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception error) {
            toast("Tidak dapat membuka WhatsApp: " + error.getMessage());
        }
    }

    private void showForm(String title, LinkedHashMap<String, String> fields, FormCallback callback) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(18), dp(8), dp(18), dp(8));
        scroll.addView(container);
        LinkedHashMap<String, EditText> controls = new LinkedHashMap<>();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            TextView label = text(field.getKey(), 12, Color.rgb(71, 85, 105), true);
            label.setPadding(0, dp(8), 0, dp(3));
            container.addView(label);
            EditText input = new EditText(this);
            input.setText(field.getValue());
            input.setTextSize(15);
            input.setPadding(dp(10), dp(8), dp(10), dp(8));
            input.setSingleLine(field.getKey().length() < 18 && !"description".equals(field.getKey()));
            if (field.getKey().toLowerCase(Locale.ROOT).contains("password")) {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            } else if ("description".equals(field.getKey()) || "komentar_lama".equals(field.getKey())) {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                input.setMinLines(3);
            }
            container.addView(input);
            controls.put(field.getKey(), input);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setPositiveButton("Simpan", null).setNegativeButton("Batal", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            for (Map.Entry<String, EditText> entry : controls.entrySet()) {
                result.put(entry.getKey(), entry.getValue().getText().toString().trim());
            }
            dialog.dismiss();
            callback.done(result);
        }));
        dialog.show();
    }

    private void showLongTextForm(String title, String value, StringCallback callback) {
        EditText editor = new EditText(this);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setMinLines(16);
        editor.setText(value);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(editor);
        new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setPositiveButton("Lanjut", (d, w) -> callback.accept(editor.getText().toString()))
                .setNegativeButton("Batal", null).show();
    }

    private void confirm(String message, Runnable action) {
        new AlertDialog.Builder(this).setMessage(message).setPositiveButton("Lanjut", (d, w) -> action.run())
                .setNegativeButton("Batal", null).show();
    }

    private void cardTitle(String value) {
        TextView title = text(value, 17, Color.WHITE, true);
        title.setPadding(dp(2), dp(16), 0, dp(8));
        page.addView(title);
    }

    private void addText(String value) {
        TextView view = text(value, 14, Color.rgb(203, 213, 225), false);
        view.setPadding(dp(4), dp(4), dp(4), dp(10));
        page.addView(view);
    }

    private LinearLayout card(String title, String details) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setBackgroundColor(Color.rgb(30, 41, 59));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(5), 0, dp(5));
        page.addView(box, params);
        TextView heading = text(title, 15, Color.WHITE, true);
        box.addView(heading);
        TextView body = text(details, 12, Color.rgb(203, 213, 225), false);
        body.setPadding(0, dp(4), 0, dp(8));
        box.addView(body);
        return box;
    }

    private void addButton(String label, int color, Runnable action) {
        Button button = smallButton(label, color, action);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(4), 0, dp(4));
        page.addView(button, params);
    }

    private void addInlineButton(LinearLayout parent, String label, int color, Runnable action) {
        Button button = smallButton(label, color, action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(38));
        params.setMargins(0, dp(2), dp(6), dp(2));
        parent.addView(button, params);
    }

    private Button smallButton(String label, int color, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setMinHeight(dp(38));
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static LinkedHashMap<String, String> map(String... pairs) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) result.put(pairs[i], pairs[i + 1]);
        return result;
    }

    private static void put(Map<String, String> fields, String key, JSONObject value, String fallback) {
        fields.put(key, value == null ? fallback : value.optString(key, fallback));
    }

    private static String rupiah(long amount) {
        NumberFormat format = NumberFormat.getNumberInstance(new Locale("id", "ID"));
        return "Rp " + format.format(amount);
    }

    private static String csvCell(String value) {
        String safe = value == null ? "" : value;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private String readUri(Uri uri) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IllegalStateException("File tidak bisa dibuka.");
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            if (output.size() > 5 * 1024 * 1024) throw new IllegalArgumentException("File melebihi batas 5 MB.");
            return output.toString("UTF-8");
        }
    }

    private static String join(List<String> strings, String separator) {
        StringBuilder result = new StringBuilder();
        for (String value : strings) {
            if (result.length() > 0) result.append(separator);
            result.append(value);
        }
        return result.toString();
    }
}
