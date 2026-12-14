package id.rtrwnet.billing;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class DirectApiClient {
    private static final String ISOLIR_PROFILE = "ISOLIR";
    private final SharedPreferences storage;
    private String host;
    private int port;
    private String username;
    private String password;
    private String routerName;
    private final SecureRandom random = new SecureRandom();

    DirectApiClient(Context context) {
        storage = context.getSharedPreferences("rtrw_native_data", Context.MODE_PRIVATE);
    }

    boolean isConnected() {
        return host != null && !host.isEmpty() && username != null && !username.isEmpty();
    }

    JSONObject get(String action) throws Exception {
        return dispatch(action, null);
    }

    JSONObject post(String action, Map<String, String> fields) throws Exception {
        return dispatch(action, fields == null ? new LinkedHashMap<String, String>() : fields);
    }

    private JSONObject dispatch(String action, Map<String, String> fields) throws Exception {
        int queryStart = action.indexOf('&');
        if (queryStart >= 0) {
            Map<String, String> queryFields = new LinkedHashMap<>();
            if (fields != null) queryFields.putAll(fields);
            for (String part : action.substring(queryStart + 1).split("&")) {
                int equals = part.indexOf('=');
                if (equals > 0) queryFields.put(part.substring(0, equals), part.substring(equals + 1));
            }
            fields = queryFields;
            action = action.substring(0, queryStart);
        }
        if ("check_session".equals(action)) {
            JSONObject result = success();
            result.put("connected", isConnected());
            if (isConnected()) {
                JSONObject router = new JSONObject();
                router.put("nama", routerName == null ? host : routerName);
                router.put("host", host);
                router.put("port", port);
                result.put("router", router);
            } else {
                result.put("router", JSONObject.NULL);
            }
            return result;
        }
        if ("login_router".equals(action)) return login(fields);
        if ("logout_router".equals(action)) {
            host = null; username = null; password = null; routerName = null; port = 8728;
            return success();
        }
        if ("get_settings".equals(action)) return result("settings", settings());
        if ("get_presets".equals(action)) {
            JSONObject result = success();
            JSONObject presets = presets();
            result.put("proxy_preset", presets.optString("proxy"));
            result.put("voucher_preset", presets.optString("voucher"));
            return result;
        }
        if ("save_presets".equals(action)) return savePreset(fields);
        if ("get_operations".equals(action)) return getOperations();
        if ("create_ticket".equals(action)) return createTicket(fields);
        if ("update_ticket".equals(action)) return updateTicket(fields);
        if ("export_backup".equals(action)) return result("backup", backup());
        if ("restore_backup".equals(action)) return restoreBackup(fields);
        requireConnected();
        try (RouterOsApi api = connect()) {
            switch (action) {
                case "ping_router": return ping(api);
                case "dashboard_data": return dashboard(api);
                case "list_profiles": return result("profiles", profiles(api, value(fields, "service", "PPPOE")));
                case "save_profile": return saveProfile(api, fields);
                case "delete_profile": return deleteProfile(api, fields);
                case "save_user": return saveUser(api, fields);
                case "toggle_isolir": return toggleUser(api, fields);
                case "delete_user": return deleteUser(api, fields);
                case "generate_vouchers": return generateVouchers(api, fields);
                case "get_vouchers": return result("data", vouchers(api));
                case "delete_voucher_single": return deleteVoucher(api, value(fields, "username", ""));
                case "delete_voucher_batch": return deleteVoucherBatch(api, value(fields, "batch_id", ""));
                case "add_voucher_uptime": return addVoucherUptime(api, fields);
                case "save_settings": return saveSettings(api, fields);
                case "get_network_health": return networkHealth(api);
                case "set_interface_status": return setInterfaceStatus(api, fields);
                case "kick_active": return kickActive(api, fields);
                case "apply_preset": return applyPreset(api, fields);
                case "client_cek": return findCustomer(api, value(fields, "query", ""));
                case "confirm_payment": return confirmPayment(api, value(fields, "username", ""));
                case "run_scheduler": return runScheduler(api);
                default: throw new IllegalArgumentException("Aksi native tidak dikenal: " + action);
            }
        } catch (IOException error) {
            throw new IOException("RouterOS: " + error.getMessage(), error);
        }
    }

    private JSONObject login(Map<String, String> fields) throws Exception {
        String enteredHost = value(fields, "host", "").trim();
        String enteredUser = value(fields, "user", "").trim();
        String enteredPassword = value(fields, "pass", "");
        if (enteredHost.isEmpty() || enteredUser.isEmpty()) throw new IllegalArgumentException("Host dan username MikroTik wajib diisi.");
        int selectedPort = 8728;
        String cleanHost = enteredHost;
        int colon = enteredHost.lastIndexOf(':');
        if (colon > 0 && enteredHost.indexOf(':') == colon) {
            try {
                selectedPort = Integer.parseInt(enteredHost.substring(colon + 1));
                cleanHost = enteredHost.substring(0, colon);
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException("Port RouterOS tidak valid.");
            }
        }
        if (selectedPort < 1 || selectedPort > 65535) throw new IllegalArgumentException("Port RouterOS tidak valid.");
        try (RouterOsApi api = RouterOsApi.login(cleanHost, selectedPort, enteredUser, enteredPassword)) {
            String identity = api.identity();
            host = cleanHost;
            port = selectedPort;
            username = enteredUser;
            password = enteredPassword;
            routerName = identity;
            JSONObject result = success();
            JSONObject router = new JSONObject();
            router.put("nama", identity);
            router.put("id", identity);
            router.put("host", cleanHost);
            router.put("port", selectedPort);
            result.put("router", router);
            return result;
        }
    }

    private RouterOsApi connect() throws Exception {
        requireConnected();
        return RouterOsApi.login(host, port, username, password);
    }

    private void requireConnected() {
        if (!isConnected()) throw new IllegalStateException("Hubungkan MikroTik terlebih dahulu.");
    }

    private JSONObject ping(RouterOsApi api) throws Exception {
        Map<String, String> identity = first(api.query("/system/identity/print"));
        Map<String, String> resource = first(api.query("/system/resource/print"));
        JSONObject result = success();
        result.put("router", defaultValue(identity, "name", routerName));
        result.put("host", host);
        result.put("uptime", defaultValue(resource, "uptime", "-"));
        result.put("cpu_load", defaultValue(resource, "cpu-load", "-"));
        return result;
    }

    private JSONObject dashboard(RouterOsApi api) throws Exception {
        JSONArray customers = customerArray(api);
        int active = 0, isolated = 0;
        long income = 0;
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.getJSONObject(i);
            if ("Aktif".equals(customer.optString("status"))) {
                active++;
                income += customer.optLong("harga");
            } else if ("Isolir".equals(customer.optString("status"))) isolated++;
        }
        JSONArray logs = new JSONArray();
        List<Map<String, String>> routerLogs = api.query("/log/print");
        for (int i = Math.max(0, routerLogs.size() - 15); i < routerLogs.size(); i++) {
            Map<String, String> row = routerLogs.get(i);
            JSONObject log = new JSONObject();
            log.put("aksi", defaultValue(row, "message", defaultValue(row, "topics", "RouterOS")));
            log.put("waktu", defaultValue(row, "time", ""));
            logs.put(log);
        }
        JSONObject data = new JSONObject();
        data.put("pelanggan", customers);
        data.put("total_user", customers.length());
        data.put("aktif", active);
        data.put("isolir", isolated);
        data.put("pendapatan", income);
        data.put("logs", logs);
        return result("data", data);
    }

    private JSONObject networkHealth(RouterOsApi api) throws Exception {
        JSONObject result = success();
        result.put("resource", object(first(api.query("/system/resource/print"))));
        result.put("interfaces", array(api.query("/interface/print")));
        List<Map<String, String>> sessions = new ArrayList<>();
        for (Map<String, String> row : api.query("/ppp/active/print")) {
            row.put("service", "PPPOE"); sessions.add(row);
        }
        for (Map<String, String> row : api.query("/ip/hotspot/active/print")) {
            row.put("service", "HOTSPOT"); sessions.add(row);
        }
        result.put("active_connections", array(sessions));
        result.put("dhcp_leases", array(api.query("/ip/dhcp-server/lease/print")));
        return result;
    }

    private JSONArray profiles(RouterOsApi api, String service) throws Exception {
        String path = "HOTSPOT".equalsIgnoreCase(service) ? "/ip/hotspot/user/profile/print" : "/ppp/profile/print";
        List<Map<String, String>> rows = api.query(path);
        List<Map<String, String>> result = new ArrayList<>();
        for (Map<String, String> row : rows) {
            if (!row.containsKey("name")) continue;
            Map<String, String> profile = new LinkedHashMap<>();
            profile.put("id", defaultValue(row, ".id", ""));
            profile.put("name", row.get("name"));
            profile.put("rate_limit", defaultValue(row, "rate-limit", ""));
            profile.put("local_address", defaultValue(row, "local-address", ""));
            profile.put("remote_address", defaultValue(row, "remote-address", ""));
            profile.put("session_timeout", defaultValue(row, "session-timeout", ""));
            profile.put("shared_users", defaultValue(row, "shared-users", ""));
            result.add(profile);
        }
        Collections.sort(result, (left, right) -> {
            if ("default".equals(left.get("name"))) return -1;
            if ("default".equals(right.get("name"))) return 1;
            return left.get("name").compareToIgnoreCase(right.get("name"));
        });
        return array(result);
    }

    private JSONObject saveProfile(RouterOsApi api, Map<String, String> fields) throws Exception {
        String service = value(fields, "service", "").toUpperCase(Locale.ROOT);
        String name = value(fields, "name", "").trim();
        String rate = value(fields, "rate_limit", "").trim();
        String id = value(fields, "profile_id", "");
        if (!"PPPOE".equals(service) && !"HOTSPOT".equals(service)) throw new IllegalArgumentException("Tipe layanan profile tidak valid.");
        if (name.isEmpty() || name.length() > 64 || name.matches(".*[\\r\\n#].*")) throw new IllegalArgumentException("Nama profile tidak valid.");
        if (!validRate(rate)) throw new IllegalArgumentException("Format bandwidth tidak valid.");
        String root = "PPPOE".equals(service) ? "/ppp/profile" : "/ip/hotspot/user/profile";
        List<Map<String, String>> all = profilesRows(api, service);
        if (!id.isEmpty()) {
            Map<String, String> current = findById(all, id);
            if (current == null || "default".equals(current.get("name"))) throw new IllegalArgumentException("Profile tidak ditemukan atau profile default tidak dapat diedit.");
            if (!current.get("name").equalsIgnoreCase(name)) {
                for (Map<String, String> row : all) if (!id.equals(row.get(".id")) && name.equalsIgnoreCase(row.get("name"))) throw new IllegalArgumentException("Nama profile sudah digunakan.");
                String accountPath = "PPPOE".equals(service) ? "/ppp/secret/print" : "/ip/hotspot/user/print";
                for (Map<String, String> account : api.query(accountPath)) {
                    if (current.get("name").equals(account.get("profile"))) throw new IllegalArgumentException("Nama profile masih digunakan akun " + account.get("name") + ".");
                }
            }
            api.execute(root + "/set", map(".id", id, "name", name, "rate-limit", rate));
        } else {
            if ("default".equals(name)) throw new IllegalArgumentException("Profile default bawaan tidak dapat dibuat ulang.");
            for (Map<String, String> row : all) if (name.equalsIgnoreCase(row.get("name"))) throw new IllegalArgumentException("Nama profile sudah digunakan.");
            api.execute(root + "/add", map("name", name, "rate-limit", rate));
        }
        audit("profile_saved", map("service", service, "name", name));
        return message("Profile berhasil disimpan di MikroTik.");
    }

    private JSONObject deleteProfile(RouterOsApi api, Map<String, String> fields) throws Exception {
        String service = value(fields, "service", "").toUpperCase(Locale.ROOT);
        String id = value(fields, "profile_id", "");
        Map<String, String> profile = findById(profilesRows(api, service), id);
        if (profile == null || "default".equals(profile.get("name"))) throw new IllegalArgumentException("Profile tidak ditemukan atau profile default tidak dapat dihapus.");
        String root = "PPPOE".equals(service) ? "/ppp/profile" : "/ip/hotspot/user/profile";
        String accounts = "PPPOE".equals(service) ? "/ppp/secret/print" : "/ip/hotspot/user/print";
        for (Map<String, String> row : api.query(accounts)) {
            if (profile.get("name").equals(row.get("profile"))) throw new IllegalArgumentException("Profile masih digunakan akun " + row.get("name") + ".");
        }
        api.execute(root + "/remove", map(".id", id));
        audit("profile_deleted", map("service", service, "profile_id", id));
        return message("Profile dihapus dari MikroTik.");
    }

    private List<Map<String, String>> profilesRows(RouterOsApi api, String service) throws IOException {
        return api.query("HOTSPOT".equalsIgnoreCase(service)
                ? "/ip/hotspot/user/profile/print" : "/ppp/profile/print");
    }

    private JSONArray customerArray(RouterOsApi api) throws Exception {
        List<Map<String, String>> queues = api.query("/queue/simple/print");
        Map<String, String> queueRates = new HashMap<>();
        for (Map<String, String> queue : queues) {
            String name = defaultValue(queue, "name", "");
            String target = defaultValue(queue, "target", "").split("/", 2)[0];
            String rate = defaultValue(queue, "max-limit", "");
            if (!name.isEmpty()) queueRates.put(name, rate);
            if (!target.isEmpty()) queueRates.put(target, rate);
        }
        Map<String, String> pppRates = profileRates(api.query("/ppp/profile/print"));
        Map<String, String> hotspotRates = profileRates(api.query("/ip/hotspot/user/profile/print"));
        JSONArray customers = new JSONArray();
        Set<String> registered = new HashSet<>();

        for (Map<String, String> secret : api.query("/ppp/secret/print")) {
            String user = defaultValue(secret, "name", "");
            if (user.isEmpty()) continue;
            String profile = defaultValue(secret, "profile", "default");
            boolean isolated = "true".equals(secret.get("disabled")) || ISOLIR_PROFILE.equalsIgnoreCase(profile);
            Map<String, String> metadata = decodeMetadata(defaultValue(secret, "comment", ""), user);
            String original = isolated ? metadata.get("original_profile") : profile;
            if (original == null || original.isEmpty() || ISOLIR_PROFILE.equalsIgnoreCase(original)) original = "default";
            String rate = defaultValue(secret, "rate-limit", defaultValue(pppRates, profile, defaultValue(queueRates, "QUEUE_" + user, "2M/10M")));
            customers.put(customer(user, "PPPOE", defaultValue(secret, "password", "123456"), profile,
                    original, rate, "", defaultValue(secret, "remote-address", ""),
                    defaultValue(secret, "caller-id", ""), metadata, isolated, defaultValue(secret, "comment", "")));
            registered.add(user.toLowerCase(Locale.ROOT));
        }

        Map<String, String> allHotspot = new HashMap<>();
        for (Map<String, String> user : api.query("/ip/hotspot/user/print")) {
            String name = defaultValue(user, "name", "");
            if (name.isEmpty() || "default-trial".equals(name) || isVoucher(user)) continue;
            String profile = defaultValue(user, "profile", "default");
            Map<String, String> metadata = decodeMetadata(defaultValue(user, "comment", ""), name);
            String rate = defaultValue(queueRates, "QUEUE_" + name, defaultValue(hotspotRates, profile, "2M/10M"));
            boolean isolated = "true".equals(user.get("disabled"));
            customers.put(customer(name, "HOTSPOT", defaultValue(user, "password", "123456"), profile,
                    profile, rate, "", "", defaultValue(user, "mac-address", ""),
                    metadata, isolated, defaultValue(user, "comment", "")));
            registered.add(name.toLowerCase(Locale.ROOT));
            allHotspot.put(name, defaultValue(user, "password", ""));
        }

        Map<String, Boolean> isolatedIps = new HashMap<>();
        for (Map<String, String> row : api.query("/ip/firewall/address-list/print", "?list=ISOLIR")) {
            String address = defaultValue(row, "address", "").split("/", 2)[0];
            if (!address.isEmpty()) isolatedIps.put(address, true);
        }
        for (Map<String, String> binding : api.query("/ip/hotspot/ip-binding/print")) {
            String mac = defaultValue(binding, "mac-address", "");
            if (mac.isEmpty()) continue;
            String type = defaultValue(binding, "type", "bypassed");
            String ip = defaultValue(binding, "address", "");
            String comment = defaultValue(binding, "comment", "");
            String user = comment.replaceAll("[^a-zA-Z0-9_]", "");
            if (user.isEmpty()) user = "MAC_" + mac.replace(":", "");
            Map<String, String> metadata = decodeMetadata(comment, user);
            boolean isolated = "blocked".equals(type) || "true".equals(binding.get("disabled"));
            customers.put(customer(user, "IP_BINDING", "123456", "default", "default",
                    ip.isEmpty() ? "2M/10M" : defaultValue(queueRates, ip, "2M/10M"),
                    ip, "", mac, metadata, isolated, comment));
            registered.add(user.toLowerCase(Locale.ROOT));
        }

        for (Map<String, String> queue : queues) {
            String queueName = defaultValue(queue, "name", "");
            if (queueName.isEmpty()) continue;
            String user = queueName.startsWith("QUEUE_") ? queueName.substring(6) : queueName;
            if (registered.contains(user.toLowerCase(Locale.ROOT))) continue;
            String target = defaultValue(queue, "target", "").split("/", 2)[0];
            String comment = defaultValue(queue, "comment", "");
            if (!queueName.startsWith("QUEUE_") && !comment.startsWith("RTRW#") && comment.isEmpty()) continue;
            Map<String, String> metadata = decodeMetadata(comment, user);
            boolean isolated = Boolean.TRUE.equals(isolatedIps.get(target)) || "true".equals(queue.get("disabled"));
            customers.put(customer(user, "IP_ISOLIR", "123456", "default", "default",
                    defaultValue(queue, "max-limit", "2M/10M"), target, "", "", metadata, isolated, comment));
            registered.add(user.toLowerCase(Locale.ROOT));
        }
        return customers;
    }

    private Map<String, String> profileRates(List<Map<String, String>> profiles) {
        Map<String, String> rates = new HashMap<>();
        for (Map<String, String> profile : profiles) rates.put(defaultValue(profile, "name", ""), defaultValue(profile, "rate-limit", ""));
        return rates;
    }

    private JSONObject customer(String user, String service, String pass, String profile, String original,
                                String rate, String ip, String remoteIp, String mac,
                                Map<String, String> metadata, boolean isolated, String comment) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("id", "PLG-" + Integer.toHexString((service + user).hashCode()).toUpperCase(Locale.ROOT));
        result.put("router_id", routerName);
        result.put("tipe_layanan", service);
        result.put("username", user);
        result.put("password", pass);
        result.put("profile", profile);
        result.put("original_profile", original);
        result.put("rate_limit", rate);
        result.put("ip_target", "IP_BINDING".equals(service) || "IP_ISOLIR".equals(service) ? ip : "");
        result.put("remote_ip", remoteIp);
        result.put("mac_address", mac);
        result.put("nama", defaultValue(metadata, "nama", user));
        result.put("whatsapp", defaultValue(metadata, "whatsapp", ""));
        result.put("paket", defaultValue(metadata, "paket", "Paket Internet"));
        result.put("harga", parseLong(metadata.get("harga"), 150000));
        result.put("jatuh_tempo", defaultValue(metadata, "jatuh_tempo", plusDays(30)));
        result.put("alamat", defaultValue(metadata, "alamat", ""));
        result.put("komentar_lama", defaultValue(metadata, "komentar_lama", ""));
        result.put("raw_comment", defaultValue(metadata, "raw_comment", comment));
        result.put("needs_setup", metadata.containsKey("needs_setup"));
        result.put("status", isolated ? "Isolir" : "Aktif");
        result.put("comment", comment);
        return result;
    }

    private Map<String, String> decodeMetadata(String comment, String fallback) {
        Map<String, String> result = new LinkedHashMap<>();
        String text = comment == null ? "" : comment.trim();
        if (text.startsWith("RTRW#") || text.startsWith("RTRW|")) {
            String delimiter = text.startsWith("RTRW#") ? "#" : "\\|";
            String[] parts = text.split(delimiter, -1);
            result.put("nama", at(parts, 1, titleName(fallback)));
            result.put("whatsapp", at(parts, 2, ""));
            result.put("harga", at(parts, 3, "150000"));
            result.put("jatuh_tempo", at(parts, 4, plusDays(30)));
            result.put("paket", at(parts, 5, "Paket Internet"));
            result.put("alamat", at(parts, 6, ""));
            result.put("komentar_lama", at(parts, 7, ""));
            String original = at(parts, 8, "default");
            result.put("original_profile", ISOLIR_PROFILE.equalsIgnoreCase(original) ? "default" : original);
        } else {
            String name = titleName(fallback);
            String whatsapp = "";
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(08\\d{8,12}|628\\d{8,12})").matcher(text);
            if (matcher.find()) {
                whatsapp = matcher.group(1);
                String cleaned = text.replace(whatsapp, "").replaceAll("^[\\-|:() ]+|[\\-|:() ]+$", "").trim();
                if (!cleaned.isEmpty()) name = cleaned;
            } else if (!text.isEmpty()) name = text;
            result.put("nama", name);
            result.put("whatsapp", whatsapp);
            result.put("harga", "150000");
            result.put("jatuh_tempo", plusDays(30));
            result.put("paket", "Paket Internet");
            result.put("alamat", "");
            result.put("komentar_lama", text);
            result.put("original_profile", "default");
            result.put("needs_setup", "true");
        }
        result.put("raw_comment", text);
        return result;
    }

    private String encodeMetadata(Map<String, String> data) {
        String name = cleanMetadata(value(data, "nama", "Pelanggan"));
        String whatsapp = value(data, "whatsapp", "").replaceAll("[#| -]", "");
        String price = value(data, "harga", "150000");
        String due = value(data, "jatuh_tempo", plusDays(30));
        String plan = cleanMetadata(value(data, "paket", "10 Mbps"));
        String address = cleanMetadata(value(data, "alamat", ""));
        String oldComment = cleanMetadata(value(data, "komentar_lama", value(data, "raw_comment", "")));
        String original = cleanMetadata(value(data, "original_profile", value(data, "profile", "default")));
        if (original.isEmpty() || ISOLIR_PROFILE.equalsIgnoreCase(original)) original = "default";
        return "RTRW#" + name + "#" + whatsapp + "#" + price + "#" + due + "#" + plan + "#" +
                address + "#" + oldComment + "#" + original;
    }

    private JSONObject saveUser(RouterOsApi api, Map<String, String> fields) throws Exception {
        String service = value(fields, "tipe_layanan", "").toUpperCase(Locale.ROOT);
        String user = value(fields, "username", "").trim();
        String profile = value(fields, "profile", "default");
        String rate = value(fields, "rate_limit", "");
        String status = value(fields, "status", "Aktif");
        if (!java.util.Arrays.asList("PPPOE", "HOTSPOT", "IP_ISOLIR", "IP_BINDING").contains(service) ||
                user.isEmpty() || user.length() > 64 || user.matches(".*[\\r\\n].*") ||
                !java.util.Arrays.asList("Aktif", "Isolir").contains(status)) {
            throw new IllegalArgumentException("Tipe layanan, username, atau status tidak valid.");
        }
        if (!validRate(rate)) throw new IllegalArgumentException("Format bandwidth tidak valid.");
        if (("PPPOE".equals(service) || "HOTSPOT".equals(service)) && value(fields, "password", "").isEmpty()) {
            throw new IllegalArgumentException("Password wajib diisi untuk PPPoE dan Hotspot.");
        }
        if ("PPPOE".equals(service) || "HOTSPOT".equals(service)) {
            boolean found = false;
            for (Map<String, String> item : profilesRows(api, service)) {
                if (profile.equals(item.get("name"))) { found = true; break; }
            }
            if (!found || ("PPPOE".equals(service) && ISOLIR_PROFILE.equalsIgnoreCase(profile))) {
                throw new IllegalArgumentException("Pilih profile yang tersedia pada MikroTik.");
            }
        }
        Map<String, String> data = new LinkedHashMap<>(fields);
        data.put("username", user);
        data.put("original_profile", profile);
        String comment = encodeMetadata(data);
        syncCustomer(api, service, "save", fields, comment);
        audit("customer_saved", map("username", user, "service", service, "profile", profile, "status", status));
        return message("Akun berhasil disimpan dan disinkronkan ke MikroTik.");
    }

    private JSONObject toggleUser(RouterOsApi api, Map<String, String> fields) throws Exception {
        String user = value(fields, "username", "");
        String service = value(fields, "tipe_layanan", "").toUpperCase(Locale.ROOT);
        JSONObject customer = findCustomerObject(customerArray(api), user, service);
        if (customer == null) throw new IllegalArgumentException("Akun tidak ditemukan di MikroTik.");
        String status = "Aktif".equals(customer.optString("status")) ? "Isolir" : "Aktif";
        Map<String, String> data = jsonMap(customer);
        data.put("status", status);
        syncCustomer(api, service, "toggle", data, encodeMetadata(data));
        audit("customer_status_changed", map("username", user, "service", service, "status", status));
        JSONObject result = message("Status akun berhasil diperbarui.");
        result.put("new_status", status);
        return result;
    }

    private JSONObject deleteUser(RouterOsApi api, Map<String, String> fields) throws Exception {
        String user = value(fields, "username", "");
        String service = value(fields, "tipe_layanan", "").toUpperCase(Locale.ROOT);
        JSONObject customer = findCustomerObject(customerArray(api), user, service);
        if (customer == null) throw new IllegalArgumentException("Akun tidak ditemukan di MikroTik.");
        syncCustomer(api, service, "delete", jsonMap(customer), "");
        audit("customer_deleted", map("username", user, "service", service));
        return message("Akun berhasil dihapus dari MikroTik.");
    }

    private void syncCustomer(RouterOsApi api, String service, String action, Map<String, String> data,
                              String comment) throws Exception {
        String user = value(data, "username", "");
        String profile = value(data, "profile", "default");
        String password = value(data, "password", "123456");
        String rate = value(data, "rate_limit", "2M/10M");
        String ip = value(data, "ip_target", value(data, "remote_ip", ""));
        String mac = value(data, "mac_address", "");
        boolean active = "Aktif".equals(value(data, "status", "Aktif"));
        if ("PPPOE".equals(service)) {
            Map<String, String> existing = findBy(api.query("/ppp/secret/print", "?name=" + user), "name", user);
            if ("delete".equals(action)) {
                if (existing != null) api.execute("/ppp/secret/remove", map(".id", existing.get(".id")));
                kick(api, user, "PPPOE");
                return;
            }
            if ("toggle".equals(action)) {
                if (existing == null) throw new IOException("Secret PPP tidak ditemukan.");
                if (active) {
                    profile = value(data, "original_profile", profile);
                    if (profile.isEmpty() || ISOLIR_PROFILE.equalsIgnoreCase(profile)) profile = "default";
                } else {
                    ensurePppProfile(api, ISOLIR_PROFILE, "128k/128k");
                    profile = ISOLIR_PROFILE;
                }
                api.execute("/ppp/secret/set", map(".id", existing.get(".id"), "profile", profile, "disabled", "no",
                        "comment", active ? comment : comment));
                kick(api, user, "PPPOE");
                return;
            }
            Map<String, String> params = map("name", user, "password", password, "service", "pppoe",
                    "profile", profile, "disabled", active ? "no" : "yes", "comment", comment);
            String remote = value(data, "remote_ip", "");
            if (!remote.isEmpty()) params.put("remote-address", remote);
            if (existing == null) api.execute("/ppp/secret/add", params);
            else { params.put(".id", existing.get(".id")); params.remove("name"); api.execute("/ppp/secret/set", params); }
            return;
        }
        if ("HOTSPOT".equals(service)) {
            Map<String, String> existing = findBy(api.query("/ip/hotspot/user/print", "?name=" + user), "name", user);
            if ("delete".equals(action)) {
                if (existing != null) api.execute("/ip/hotspot/user/remove", map(".id", existing.get(".id")));
                kick(api, user, "HOTSPOT");
                return;
            }
            Map<String, String> params = map("name", user, "password", password, "profile", profile,
                    "disabled", active ? "no" : "yes", "comment", comment);
            if (existing == null) api.execute("/ip/hotspot/user/add", params);
            else { params.put(".id", existing.get(".id")); params.remove("name"); api.execute("/ip/hotspot/user/set", params); }
            if ("toggle".equals(action)) kick(api, user, "HOTSPOT");
            return;
        }
        if ("IP_ISOLIR".equals(service)) {
            if ("delete".equals(action)) {
                setIsolirIp(api, ip, false);
                removeQueue(api, user);
            } else {
                setIsolirIp(api, ip, !active);
                if (!ip.isEmpty()) setSimpleQueue(api, user, ip, rate, comment);
            }
            return;
        }
        if ("IP_BINDING".equals(service)) {
            if ("delete".equals(action)) {
                removeByNameOrField(api, "/ip/hotspot/ip-binding", "mac-address", mac);
                removeQueue(api, user);
                return;
            }
            setBinding(api, mac, ip, active ? "bypassed" : "blocked", comment);
            if (!ip.isEmpty()) setSimpleQueue(api, user, ip, rate, comment);
        }
    }

    private void ensurePppProfile(RouterOsApi api, String profile, String rate) throws IOException {
        Map<String, String> existing = findBy(api.query("/ppp/profile/print", "?name=" + profile), "name", profile);
        if (existing == null) api.execute("/ppp/profile/add", map("name", profile, "rate-limit", rate));
    }

    private void setIsolirIp(RouterOsApi api, String ip, boolean isolate) throws IOException {
        if (ip.isEmpty()) return;
        String clean = ip.split("/", 2)[0];
        List<Map<String, String>> matches = api.query("/ip/firewall/address-list/print", "?list=ISOLIR");
        Map<String, String> existing = null;
        for (Map<String, String> row : matches) if (clean.equals(defaultValue(row, "address", "").split("/", 2)[0])) existing = row;
        if (isolate && existing == null) {
            api.execute("/ip/firewall/address-list/add", map("list", "ISOLIR", "address", clean, "comment", "Tagihan_Belum_Bayar"));
        } else if (!isolate && existing != null) {
            api.execute("/ip/firewall/address-list/remove", map(".id", existing.get(".id")));
        }
    }

    private void setSimpleQueue(RouterOsApi api, String user, String target, String rate, String comment) throws IOException {
        String name = user.startsWith("QUEUE_") ? user : "QUEUE_" + user;
        Map<String, String> existing = findBy(api.query("/queue/simple/print", "?name=" + name), "name", name);
        Map<String, String> params = map("name", name, "target", target, "max-limit", rate, "comment", comment, "disabled", "no");
        if (existing == null) api.execute("/queue/simple/add", params);
        else { params.put(".id", existing.get(".id")); api.execute("/queue/simple/set", params); }
    }

    private void removeQueue(RouterOsApi api, String user) throws IOException {
        String name = user.startsWith("QUEUE_") ? user : "QUEUE_" + user;
        Map<String, String> existing = findBy(api.query("/queue/simple/print", "?name=" + name), "name", name);
        if (existing != null) api.execute("/queue/simple/remove", map(".id", existing.get(".id")));
    }

    private void setBinding(RouterOsApi api, String mac, String ip, String type, String comment) throws IOException {
        if (mac.isEmpty()) throw new IllegalArgumentException("MAC address wajib untuk IP-Binding.");
        Map<String, String> existing = findBy(api.query("/ip/hotspot/ip-binding/print", "?mac-address=" + mac), "mac-address", mac);
        Map<String, String> params = map("mac-address", mac, "address", ip, "type", type, "disabled", "no", "comment", comment);
        if (existing == null) api.execute("/ip/hotspot/ip-binding/add", params);
        else { params.put(".id", existing.get(".id")); api.execute("/ip/hotspot/ip-binding/set", params); }
    }

    private void kick(RouterOsApi api, String user, String service) throws IOException {
        boolean hotspot = "HOTSPOT".equals(service);
        String path = hotspot ? "/ip/hotspot/active/print" : "/ppp/active/print";
        String key = hotspot ? "user" : "name";
        String root = hotspot ? "/ip/hotspot/active" : "/ppp/active";
        for (Map<String, String> session : api.query(path, "?" + key + "=" + user)) {
            if (session.containsKey(".id")) api.execute(root + "/remove", map(".id", session.get(".id")));
        }
    }

    private void removeByNameOrField(RouterOsApi api, String root, String field, String value) throws IOException {
        Map<String, String> row = findBy(api.query(root + "/print", "?" + field + "=" + value), field, value);
        if (row != null) api.execute(root + "/remove", map(".id", row.get(".id")));
    }

    private JSONObject findCustomer(RouterOsApi api, String identifier) throws Exception {
        if (identifier.trim().isEmpty()) throw new IllegalArgumentException("Masukkan ID pelanggan atau WhatsApp.");
        JSONArray customers = customerArray(api);
        for (int i = 0; i < customers.length(); i++) {
            JSONObject item = customers.getJSONObject(i);
            if (identifier.equalsIgnoreCase(item.optString("username")) ||
                    identifier.equalsIgnoreCase(item.optString("id")) ||
                    identifier.equalsIgnoreCase(item.optString("whatsapp"))) return result("pelanggan", item);
        }
        throw new IllegalArgumentException("Data pelanggan tidak ditemukan.");
    }

    private JSONObject confirmPayment(RouterOsApi api, String user) throws Exception {
        JSONObject customer = findCustomerObject(customerArray(api), user, "");
        if (customer == null) throw new IllegalArgumentException("Akun pelanggan tidak ditemukan.");
        String newDue = plusDaysFrom(customer.optString("jatuh_tempo"), 30);
        JSONObject changed = new JSONObject(customer.toString());
        changed.put("status", "Aktif");
        changed.put("jatuh_tempo", newDue);
        Map<String, String> data = jsonMap(changed);
        syncCustomer(api, customer.optString("tipe_layanan"), "toggle", data, encodeMetadata(data));
        JSONObject payment = new JSONObject();
        payment.put("at", now());
        payment.put("username", user);
        payment.put("service", customer.optString("tipe_layanan"));
        payment.put("amount", customer.optLong("harga"));
        payment.put("method", "manual");
        payment.put("new_due_date", newDue);
        appendOperation("payments", payment, 5000);
        audit("payment_confirmed", map("username", user, "amount", String.valueOf(customer.optLong("harga")), "new_due_date", newDue));
        return message("Pembayaran " + user + " dikonfirmasi. Tempo diperpanjang sampai " + newDue + ".");
    }

    private JSONObject runScheduler(RouterOsApi api) throws Exception {
        JSONObject settings = settings();
        if (!settings.optBoolean("auto_isolir", true)) {
            JSONObject result = message("Auto-isolir dinonaktifkan di pengaturan.");
            result.put("total_isolated", 0);
            result.put("isolated_users", new JSONArray());
            return result;
        }
        int grace = Math.max(0, settings.optInt("grace_days", 0));
        String cutoff = plusDaysFrom(now().substring(0, 10), -grace);
        JSONArray customers = customerArray(api);
        JSONArray isolated = new JSONArray();
        for (int i = 0; i < customers.length(); i++) {
            JSONObject customer = customers.getJSONObject(i);
            if (!"Aktif".equals(customer.optString("status")) ||
                    customer.optString("jatuh_tempo").isEmpty() ||
                    customer.optString("jatuh_tempo").compareTo(cutoff) > 0) continue;
            JSONObject changed = new JSONObject(customer.toString());
            changed.put("status", "Isolir");
            Map<String, String> data = jsonMap(changed);
            syncCustomer(api, customer.optString("tipe_layanan"), "toggle", data, encodeMetadata(data));
            isolated.put(customer.optString("username"));
        }
        JSONObject result = message("Pemeriksaan jatuh tempo selesai.");
        result.put("total_isolated", isolated.length());
        result.put("isolated_users", isolated);
        return result;
    }

    private JSONArray vouchers(RouterOsApi api) throws Exception {
        JSONArray result = new JSONArray();
        for (Map<String, String> row : api.query("/ip/hotspot/user/print")) {
            if (!isVoucher(row)) continue;
            String comment = defaultValue(row, "comment", "");
            java.util.regex.Matcher batch = java.util.regex.Pattern.compile("BATCH:([A-Za-z0-9_-]+)").matcher(comment);
            java.util.regex.Matcher price = java.util.regex.Pattern.compile("PRICE:(\\d+)").matcher(comment);
            JSONObject voucher = new JSONObject();
            voucher.put("router_id", routerName);
            voucher.put("username", defaultValue(row, "name", ""));
            voucher.put("password", defaultValue(row, "password", defaultValue(row, "name", "")));
            voucher.put("profile", defaultValue(row, "profile", "default"));
            voucher.put("time_limit", defaultValue(row, "limit-uptime", ""));
            voucher.put("uptime_used", defaultValue(row, "uptime", "0s"));
            voucher.put("bytes_in", parseLong(row.get("bytes-in"), 0));
            voucher.put("bytes_out", parseLong(row.get("bytes-out"), 0));
            voucher.put("comment", comment);
            voucher.put("batch_id", batch.find() ? batch.group(1) : "VCH-DEFAULT");
            voucher.put("harga", price.find() ? parseLong(price.group(1), 5000) : 5000);
            voucher.put("disabled", "true".equals(row.get("disabled")));
            result.put(voucher);
        }
        return result;
    }

    private boolean isVoucher(Map<String, String> row) {
        String comment = defaultValue(row, "comment", "");
        String name = defaultValue(row, "name", "");
        String pass = defaultValue(row, "password", "");
        return comment.toLowerCase(Locale.ROOT).contains("batch:") ||
                comment.toLowerCase(Locale.ROOT).contains("vch-") ||
                comment.toLowerCase(Locale.ROOT).contains("mikhmon") ||
                !defaultValue(row, "limit-uptime", "").isEmpty() ||
                (!name.isEmpty() && name.equals(pass) && name.length() <= 12);
    }

    private JSONObject generateVouchers(RouterOsApi api, Map<String, String> fields) throws Exception {
        int quantity = integer(fields, "qty", 0);
        int length = integer(fields, "char_len", 0);
        String prefix = value(fields, "prefix", "").trim().toUpperCase(Locale.ROOT);
        String batchName = value(fields, "custom_batch", "").trim().toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9_-]+", "-").replaceAll("^-|-$", "");
        String mode = value(fields, "mode", "same");
        String profile = value(fields, "profile", "default");
        String timeLimit = value(fields, "time_limit", "");
        int price = integer(fields, "harga", 0);
        String characterType = value(fields, "char_type", "mix");
        if (quantity < 1 || quantity > 200 || !oneOf(String.valueOf(length), "4", "5", "6") ||
                prefix.length() > 32 || !prefix.matches("[A-Z0-9_-]*") ||
                batchName.length() > 32 || !oneOf(mode, "same", "diff") ||
                !oneOf(characterType, "mix", "num", "lower") || price < 0 ||
                (!timeLimit.isEmpty() && !timeLimit.matches("(\\d+[wdhms])+"))) {
            throw new IllegalArgumentException("Pengaturan voucher tidak valid.");
        }
        boolean profileExists = false;
        for (Map<String, String> item : profilesRows(api, "HOTSPOT")) {
            if (profile.equals(item.get("name"))) { profileExists = true; break; }
        }
        if (!profileExists) throw new IllegalArgumentException("Profile Hotspot tidak ditemukan.");
        Set<String> existing = new HashSet<>();
        for (Map<String, String> item : api.query("/ip/hotspot/user/print")) {
            existing.add(defaultValue(item, "name", "").toLowerCase(Locale.ROOT));
        }
        String chars = "num".equals(characterType) ? "0123456789" :
                ("lower".equals(characterType) ? "abcdefghijklmnopqrstuvwxyz" : "ABCDEFGHJKLMNPQRSTUVWXYZ23456789");
        List<Map<String, String>> generated = new ArrayList<>();
        int attempts = 0;
        while (generated.size() < quantity && attempts++ < quantity * 20) {
            String user = prefix + randomCode(chars, length);
            if (!existing.add(user.toLowerCase(Locale.ROOT))) continue;
            String pass = "same".equals(mode) ? user : randomCode(chars, length);
            generated.add(map("username", user, "password", pass, "profile", profile,
                    "time_limit", timeLimit, "harga", String.valueOf(price)));
        }
        if (generated.size() != quantity) throw new IllegalArgumentException("Tidak berhasil membuat kode voucher unik. Ubah prefix atau panjang karakter.");
        String stamp = new SimpleDateFormat("yyMMddHHmmss", Locale.US).format(new Date());
        String batchId = (batchName.isEmpty() ? "VCH" : batchName) + "-" + stamp;
        String comment = "BATCH:" + batchId + " PRICE:" + price;
        int created = 0;
        try {
            for (Map<String, String> voucher : generated) {
                Map<String, String> params = map("name", voucher.get("username"), "password", voucher.get("password"),
                        "profile", profile, "comment", comment);
                if (!timeLimit.isEmpty()) params.put("limit-uptime", timeLimit);
                api.execute("/ip/hotspot/user/add", params);
                created++;
            }
        } catch (IOException error) {
            deleteBatch(api, batchId);
            throw new IOException("Pembuatan voucher gagal pada " + created + "/" + quantity + "; batch yang dibuat telah dibersihkan. " + error.getMessage(), error);
        }
        JSONArray output = new JSONArray();
        for (Map<String, String> voucher : generated) {
            JSONObject item = new JSONObject(voucher);
            item.put("batch_id", batchId);
            output.put(item);
        }
        JSONObject result = message(quantity + " voucher berhasil dibuat di MikroTik.");
        result.put("batch_id", batchId);
        result.put("vouchers", output);
        return result;
    }

    private JSONObject deleteVoucher(RouterOsApi api, String user) throws Exception {
        Map<String, String> row = findBy(api.query("/ip/hotspot/user/print", "?name=" + user), "name", user);
        if (row == null || !isVoucher(row)) throw new IllegalArgumentException("Voucher tidak ditemukan.");
        api.execute("/ip/hotspot/user/remove", map(".id", row.get(".id")));
        kick(api, user, "HOTSPOT");
        return message("Voucher berhasil dihapus dari MikroTik.");
    }

    private JSONObject deleteVoucherBatch(RouterOsApi api, String batchId) throws Exception {
        int count = deleteBatch(api, batchId);
        if (count == 0) throw new IllegalArgumentException("Batch voucher tidak ditemukan.");
        return message(count + " voucher dari batch " + batchId + " berhasil dihapus.");
    }

    private int deleteBatch(RouterOsApi api, String batchId) throws IOException {
        int count = 0;
        String marker = "BATCH:" + batchId;
        for (Map<String, String> row : api.query("/ip/hotspot/user/print")) {
            if (defaultValue(row, "comment", "").contains(marker) && row.containsKey(".id")) {
                api.execute("/ip/hotspot/user/remove", map(".id", row.get(".id")));
                count++;
            }
        }
        return count;
    }

    private JSONObject addVoucherUptime(RouterOsApi api, Map<String, String> fields) throws Exception {
        String user = value(fields, "username", "");
        String duration = value(fields, "extra_time", "");
        if (!duration.matches("(\\d+[wdhms])+")) throw new IllegalArgumentException("Format tambahan waktu tidak valid.");
        Map<String, String> row = findBy(api.query("/ip/hotspot/user/print", "?name=" + user), "name", user);
        if (row == null || !isVoucher(row)) throw new IllegalArgumentException("Voucher tidak ditemukan.");
        long seconds = durationSeconds(defaultValue(row, "limit-uptime", "")) + durationSeconds(duration);
        if (seconds <= 0) seconds = 3600;
        String total = durationString(seconds);
        api.execute("/ip/hotspot/user/set", map(".id", row.get(".id"), "limit-uptime", total));
        return message("Waktu voucher berhasil ditambahkan.");
    }

    private JSONObject saveSettings(RouterOsApi api, Map<String, String> fields) throws Exception {
        String mode = value(fields, "isolir_mode", "DROP").toUpperCase(Locale.ROOT);
        String timeMode = value(fields, "time_mode", "auto");
        int proxyPort = integer(fields, "proxy_port", 8080);
        int httpPort = integer(fields, "landing_http_port", 80);
        int manualDiff = integer(fields, "manual_time_diff", 0);
        if (!oneOf(mode, "DROP", "PROXY") || !oneOf(timeMode, "auto", "manual") ||
                proxyPort < 1 || proxyPort > 65535 || httpPort < 1 || httpPort > 65535) {
            throw new IllegalArgumentException("Pengaturan yang dikirim tidak valid.");
        }
        setupIsolirRules(api, mode, proxyPort);
        JSONObject settings = settings();
        settings.put("isolir_mode", mode);
        settings.put("proxy_port", proxyPort);
        settings.put("landing_http_port", httpPort);
        settings.put("time_mode", timeMode);
        settings.put("manual_time_diff", manualDiff);
        storage.edit().putString("settings", settings.toString()).apply();
        JSONObject result = message("Pengaturan berhasil disimpan dan diterapkan ke MikroTik.");
        result.put("settings", settings);
        return result;
    }

    private void setupIsolirRules(RouterOsApi api, String mode, int proxyPort) throws IOException {
        Map<String, String> filter = findBy(api.query("/ip/firewall/filter/print", "?comment=RTRW_ISOLIR_DROP"),
                "comment", "RTRW_ISOLIR_DROP");
        Map<String, String> nat = findBy(api.query("/ip/firewall/nat/print", "?comment=RTRW_ISOLIR_REDIRECT"),
                "comment", "RTRW_ISOLIR_REDIRECT");
        if ("DROP".equals(mode)) {
            if (filter == null) api.execute("/ip/firewall/filter/add", map("chain", "forward",
                    "src-address-list", "ISOLIR", "action", "drop", "comment", "RTRW_ISOLIR_DROP"));
            else api.execute("/ip/firewall/filter/set", map(".id", filter.get(".id"), "disabled", "no"));
            if (nat != null) api.execute("/ip/firewall/nat/set", map(".id", nat.get(".id"), "disabled", "yes"));
        } else {
            api.execute("/ip/proxy/set", map("enabled", "yes", "port", String.valueOf(proxyPort)));
            if (nat == null) api.execute("/ip/firewall/nat/add", map("chain", "dstnat", "protocol", "tcp",
                    "dst-port", "80", "src-address-list", "ISOLIR", "action", "redirect",
                    "to-ports", String.valueOf(proxyPort), "comment", "RTRW_ISOLIR_REDIRECT"));
            else api.execute("/ip/firewall/nat/set", map(".id", nat.get(".id"), "disabled", "no",
                    "to-ports", String.valueOf(proxyPort)));
            if (filter != null) api.execute("/ip/firewall/filter/set", map(".id", filter.get(".id"), "disabled", "yes"));
        }
    }

    private JSONObject setInterfaceStatus(RouterOsApi api, Map<String, String> fields) throws Exception {
        String name = value(fields, "name", "");
        String disabled = value(fields, "disabled", "");
        Map<String, String> row = findBy(api.query("/interface/print", "?name=" + name), "name", name);
        if (row == null || !oneOf(disabled, "yes", "no")) throw new IllegalArgumentException("Interface atau status tidak valid.");
        api.execute("/interface/set", map(".id", row.get(".id"), "disabled", disabled));
        return message("Status interface berhasil diperbarui.");
    }

    private JSONObject kickActive(RouterOsApi api, Map<String, String> fields) throws Exception {
        String user = value(fields, "username", "");
        String service = value(fields, "service", "").toUpperCase(Locale.ROOT);
        if (!oneOf(service, "PPPOE", "HOTSPOT") || user.isEmpty()) throw new IllegalArgumentException("Akun aktif tidak valid.");
        kick(api, user, service);
        return message("Sesi " + user + " berhasil diputus.");
    }

    private JSONObject applyPreset(RouterOsApi api, Map<String, String> fields) throws Exception {
        String type = value(fields, "type", "");
        String html = value(fields, "html", "");
        if (!oneOf(type, "proxy", "voucher") || html.trim().isEmpty() || html.length() > 49152) {
            throw new IllegalArgumentException("Preset tidak valid atau melebihi 48 KB.");
        }
        if ("voucher".equals(type)) {
            if (!html.contains("$(link-login-only)") ||
                    !java.util.regex.Pattern.compile("<input\\b[^>]*\\bname\\s*=\\s*[\"']username[\"']", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html).find()) {
                throw new IllegalArgumentException("Halaman voucher wajib menyertakan $(link-login-only) dan field username.");
            }
            deployHotspotTemplate(api, html);
            JSONObject saved = presets();
            saved.put("voucher", html);
            storage.edit().putString("presets", saved.toString()).apply();
            return message("Halaman voucher diterapkan ke direktori Hotspot MikroTik dan preset disimpan.");
        }
        JSONObject settings = settings();
        int proxyPort = settings.optInt("proxy_port", 8080);
        setupIsolirRules(api, "PROXY", proxyPort);
        settings.put("isolir_mode", "PROXY");
        storage.edit().putString("settings", settings.toString()).apply();
        JSONObject saved = presets();
        saved.put("proxy", html);
        storage.edit().putString("presets", saved.toString()).apply();
        return message("Mode Web Proxy dan redirect isolir diterapkan. RouterOS Web Proxy tidak menyajikan HTML kustom; gunakan web server yang dapat dijangkau pelanggan untuk menayangkan halaman.");
    }

    private void deployHotspotTemplate(RouterOsApi api, String html) throws IOException {
        Map<String, String> directories = new LinkedHashMap<>();
        Map<String, String> profileDirs = new HashMap<>();
        for (Map<String, String> profile : api.query("/ip/hotspot/profile/print")) {
            profileDirs.put(defaultValue(profile, "name", ""), defaultValue(profile, "html-directory", "hotspot"));
        }
        for (Map<String, String> server : api.query("/ip/hotspot/print")) {
            String profile = defaultValue(server, "profile", "default");
            String dir = defaultValue(profileDirs, profile, "hotspot").replaceAll("^/+|/+$", "");
            if (dir.isEmpty() || !dir.matches("[a-zA-Z0-9._/-]+") || dir.matches("(^|/)\\.\\.?(/|$)")) {
                throw new IllegalArgumentException("Direktori HTML Hotspot tidak aman atau tidak didukung: " + dir);
            }
            directories.put(dir, dir);
        }
        if (directories.isEmpty()) throw new IllegalArgumentException("Router belum memiliki Hotspot Server.");
        for (String dir : directories.keySet()) {
            String path = dir + "/login.html";
            Map<String, String> file = findBy(api.query("/file/print", "?name=" + path), "name", path);
            if (file == null) api.execute("/file/add", map("name", path, "contents", html));
            else api.execute("/file/set", map(".id", file.get(".id"), "contents", html));
        }
    }

    private JSONObject settings() {
        JSONObject defaults = new JSONObject();
        try {
            defaults.put("isolir_mode", "DROP");
            defaults.put("proxy_port", 8080);
            defaults.put("landing_http_port", 80);
            defaults.put("time_mode", "auto");
            defaults.put("manual_time_diff", 0);
            defaults.put("auto_isolir", true);
            defaults.put("grace_days", 0);
            JSONObject saved = new JSONObject(storage.getString("settings", "{}"));
            java.util.Iterator<String> keys = saved.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                defaults.put(key, saved.get(key));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Data pengaturan lokal rusak.", error);
        }
        return defaults;
    }

    private JSONObject presets() {
        JSONObject defaults = new JSONObject();
        try {
            defaults.put("proxy", "<!doctype html><html lang=\"id\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Akses Internet Terisolir</title><style>body{font:16px system-ui;background:#0f172a;color:#e2e8f0;display:grid;place-items:center;min-height:100vh;margin:0}.card{max-width:480px;padding:32px;border:1px solid #334155;border-radius:20px;background:#1e293b;text-align:center}h1{color:#fbbf24}</style><main class=\"card\"><h1>Akses Internet Terisolir</h1><p>Layanan internet Anda sementara dibatasi karena tagihan belum dibayar. Silakan hubungi pengelola jaringan.</p></main></html>");
            defaults.put("voucher", "<!doctype html><html lang=\"id\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Voucher WiFi</title><style>body{font:16px system-ui;background:#f1f5f9;color:#0f172a;display:grid;place-items:center;min-height:100vh;margin:0}.card{max-width:480px;padding:32px;background:#fff;text-align:center}input,button{box-sizing:border-box;width:100%;padding:12px;margin:6px 0}</style><main class=\"card\"><h1>WiFi RTRW-Net</h1><p>Masukkan kode voucher untuk terhubung.</p><form action=\"$(link-login-only)\" method=\"post\"><input name=\"username\" placeholder=\"Kode voucher\" required><input name=\"password\" type=\"password\"><input type=\"hidden\" name=\"dst\" value=\"$(link-orig)\"><input type=\"hidden\" name=\"popup\" value=\"true\"><button type=\"submit\">Hubungkan</button></form></main></html>");
            JSONObject saved = new JSONObject(storage.getString("presets", "{}"));
            java.util.Iterator<String> keys = saved.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if ("proxy".equals(key) || "voucher".equals(key)) defaults.put(key, saved.getString(key));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Data preset lokal rusak.", error);
        }
        return defaults;
    }

    private JSONObject savePreset(Map<String, String> fields) throws Exception {
        String type = value(fields, "type", "");
        String html = value(fields, "html", "");
        if (!oneOf(type, "proxy", "voucher") || html.trim().isEmpty() || html.length() > 49152) {
            throw new IllegalArgumentException("Preset tidak valid atau melebihi 48 KB.");
        }
        JSONObject all = presets();
        all.put(type, html);
        storage.edit().putString("presets", all.toString()).apply();
        JSONObject result = message("Preset berhasil disimpan di perangkat.");
        result.put("preset", html);
        return result;
    }

    private JSONObject operations() {
        try {
            JSONObject saved = new JSONObject(storage.getString("operations", "{}"));
            if (!saved.has("audit")) saved.put("audit", new JSONArray());
            if (!saved.has("payments")) saved.put("payments", new JSONArray());
            if (!saved.has("tickets")) saved.put("tickets", new JSONArray());
            return saved;
        } catch (JSONException error) {
            throw new IllegalStateException("Data operasional lokal rusak.", error);
        }
    }

    private JSONObject getOperations() throws Exception {
        JSONObject operations = operations();
        JSONArray payments = reversedTail(operations.optJSONArray("payments"), 5000);
        JSONArray audit = reversedTail(operations.optJSONArray("audit"), 200);
        JSONArray tickets = reversedTail(operations.optJSONArray("tickets"), 1000);
        int paymentCount = payments.length();
        long total = 0;
        JSONObject months = new JSONObject();
        for (int i = 0; i < payments.length(); i++) {
            JSONObject payment = payments.getJSONObject(i);
            long amount = payment.optLong("amount");
            total += amount;
            String at = payment.optString("at");
            if (at.length() >= 7) months.put(at.substring(0, 7), months.optLong(at.substring(0, 7)) + amount);
        }
        JSONObject summary = new JSONObject();
        summary.put("count", paymentCount);
        summary.put("total", total);
        summary.put("by_month", months);
        JSONObject result = success();
        result.put("audit", audit);
        result.put("payments", payments);
        result.put("tickets", tickets);
        result.put("payment_summary", summary);
        return result;
    }

    private JSONObject createTicket(Map<String, String> fields) throws Exception {
        String subject = value(fields, "subject", "").trim();
        String description = value(fields, "description", "").trim();
        String user = value(fields, "username", "").trim();
        String priority = value(fields, "priority", "normal");
        if (subject.isEmpty() || subject.length() > 120 || description.isEmpty() || description.length() > 2000 ||
                user.length() > 64 || user.matches(".*[\\r\\n].*") ||
                !oneOf(priority, "low", "normal", "high", "urgent")) {
            throw new IllegalArgumentException("Judul, isi tiket, atau prioritas tidak valid.");
        }
        JSONObject ticket = new JSONObject();
        ticket.put("id", "TKT-" + randomHex(4));
        ticket.put("username", user);
        ticket.put("subject", subject);
        ticket.put("description", description);
        ticket.put("priority", priority);
        ticket.put("status", "Open");
        ticket.put("created_at", now());
        ticket.put("updated_at", now());
        appendOperation("tickets", ticket, 1000);
        JSONObject result = message("Tiket berhasil dicatat di perangkat.");
        result.put("ticket", ticket);
        return result;
    }

    private JSONObject updateTicket(Map<String, String> fields) throws Exception {
        String id = value(fields, "id", "");
        String status = value(fields, "status", "");
        String assignee = value(fields, "assignee", "");
        if (id.isEmpty() || !oneOf(status, "Open", "In Progress", "Resolved") || assignee.length() > 100) {
            throw new IllegalArgumentException("Perubahan tiket tidak valid.");
        }
        JSONObject all = operations();
        JSONArray tickets = all.optJSONArray("tickets");
        boolean found = false;
        for (int i = 0; tickets != null && i < tickets.length(); i++) {
            JSONObject ticket = tickets.optJSONObject(i);
            if (ticket == null || !id.equals(ticket.optString("id"))) continue;
            ticket.put("status", status);
            ticket.put("assignee", assignee);
            ticket.put("updated_at", now());
            found = true;
            break;
        }
        if (!found) throw new IllegalArgumentException("Tiket tidak ditemukan.");
        storage.edit().putString("operations", all.toString()).apply();
        audit("ticket_updated", map("id", id, "status", status, "assignee", assignee));
        return message("Tiket berhasil diperbarui.");
    }

    private JSONObject backup() throws Exception {
        JSONObject result = new JSONObject();
        result.put("format", "rtrw-billing-backup");
        result.put("version", 1);
        result.put("created_at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date()));
        result.put("settings", settings());
        result.put("presets", presets());
        result.put("operations", operations());
        return result;
    }

    private JSONObject restoreBackup(Map<String, String> fields) throws Exception {
        String raw = value(fields, "backup", "");
        if (raw.getBytes("UTF-8").length > 5 * 1024 * 1024) throw new IllegalArgumentException("Backup melebihi batas 5 MB.");
        JSONObject backup = new JSONObject(raw);
        if (!"rtrw-billing-backup".equals(backup.optString("format")) || backup.optInt("version") != 1) {
            throw new IllegalArgumentException("Format backup tidak dikenali.");
        }
        JSONObject newSettings = backup.optJSONObject("settings");
        JSONObject newPresets = backup.optJSONObject("presets");
        JSONObject newOperations = backup.optJSONObject("operations");
        if (newSettings == null || newPresets == null || newOperations == null ||
                !newPresets.has("proxy") || !newPresets.has("voucher") ||
                newOperations.optJSONArray("audit") == null ||
                newOperations.optJSONArray("payments") == null ||
                newOperations.optJSONArray("tickets") == null ||
                newPresets.optString("proxy").length() > 49152 ||
                newPresets.optString("voucher").length() > 49152) {
            throw new IllegalArgumentException("Data pada backup tidak valid.");
        }
        storage.edit().putString("settings", newSettings.toString())
                .putString("presets", newPresets.toString())
                .putString("operations", newOperations.toString()).apply();
        audit("backup_restored", map("created_at", backup.optString("created_at", "unknown")));
        return message("Pengaturan, preset, audit, pembayaran, dan tiket dipulihkan. Kredensial router tidak disimpan dalam backup.");
    }

    private void audit(String action, Map<String, String> details) throws JSONException {
        JSONObject entry = new JSONObject();
        entry.put("at", now());
        entry.put("router", routerName == null ? "" : routerName);
        entry.put("actor", "operator");
        entry.put("action", action);
        entry.put("details", new JSONObject(details));
        appendOperation("audit", entry, 1000);
    }

    private void appendOperation(String section, JSONObject entry, int maximum) throws JSONException {
        JSONObject all = operations();
        JSONArray rows = all.optJSONArray(section);
        if (rows == null) rows = new JSONArray();
        rows.put(entry);
        JSONArray trimmed = new JSONArray();
        int start = Math.max(0, rows.length() - maximum);
        for (int i = start; i < rows.length(); i++) trimmed.put(rows.get(i));
        all.put(section, trimmed);
        storage.edit().putString("operations", all.toString()).apply();
    }

    private JSONArray reversedTail(JSONArray source, int maximum) throws JSONException {
        JSONArray result = new JSONArray();
        if (source == null) return result;
        for (int i = source.length() - 1; i >= Math.max(0, source.length() - maximum); i--) result.put(source.get(i));
        return result;
    }

    private static JSONObject success() throws JSONException {
        return new JSONObject().put("status", "success");
    }

    private static JSONObject result(String key, Object value) throws JSONException {
        JSONObject result = success();
        result.put(key, value);
        return result;
    }

    private static JSONObject message(String message) throws JSONException {
        JSONObject result = success();
        result.put("message", message);
        return result;
    }

    private static JSONArray array(List<Map<String, String>> rows) throws JSONException {
        JSONArray result = new JSONArray();
        for (Map<String, String> row : rows) result.put(new JSONObject(row));
        return result;
    }

    private static JSONObject object(Map<String, String> row) throws JSONException {
        return new JSONObject(row);
    }

    private static Map<String, String> first(List<Map<String, String>> rows) {
        return rows == null || rows.isEmpty() ? new LinkedHashMap<String, String>() : rows.get(0);
    }

    private static Map<String, String> findBy(List<Map<String, String>> rows, String key, String value) {
        for (Map<String, String> row : rows) if (value.equals(row.get(key))) return row;
        return null;
    }

    private static Map<String, String> findById(List<Map<String, String>> rows, String id) {
        for (Map<String, String> row : rows) if (id.equals(row.get(".id"))) return row;
        return null;
    }

    private static JSONObject findCustomerObject(JSONArray rows, String identifier, String service) throws JSONException {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.getJSONObject(i);
            if ((service.isEmpty() || service.equalsIgnoreCase(item.optString("tipe_layanan"))) &&
                    (identifier.equalsIgnoreCase(item.optString("username")) || identifier.equalsIgnoreCase(item.optString("id")) ||
                            identifier.equalsIgnoreCase(item.optString("whatsapp")))) return item;
        }
        return null;
    }

    private static Map<String, String> jsonMap(JSONObject object) throws JSONException {
        Map<String, String> result = new LinkedHashMap<>();
        java.util.Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = object.get(key);
            if (value != JSONObject.NULL) result.put(key, String.valueOf(value));
        }
        return result;
    }

    private static Map<String, String> map(String... values) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < values.length; i += 2) result.put(values[i], values[i + 1]);
        return result;
    }

    private static String value(Map<String, String> fields, String key, String fallback) {
        return defaultValue(fields, key, fallback);
    }

    private static String defaultValue(Map<String, String> fields, String key, String fallback) {
        return fields == null || !fields.containsKey(key) ? fallback : fields.get(key);
    }

    private static String at(String[] values, int index, String fallback) {
        return index < values.length && !values[index].isEmpty() ? values[index] : fallback;
    }

    private static boolean validRate(String rate) {
        return rate.isEmpty() || rate.matches("\\d+(\\.\\d+)?[kKmMgG]?/\\d+(\\.\\d+)?[kKmMgG]?");
    }

    private static boolean oneOf(String value, String... options) {
        for (String option : options) if (option.equals(value)) return true;
        return false;
    }

    private static int integer(Map<String, String> fields, String key, int fallback) {
        try { return Integer.parseInt(value(fields, key, String.valueOf(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static long parseLong(String value, long fallback) {
        try { return Long.parseLong(value == null ? "" : value); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static String cleanMetadata(String value) {
        return value.replace('#', ' ').replace('|', ' ').trim();
    }

    private static String titleName(String username) {
        String[] parts = username.replace('_', ' ').replace('-', ' ').replace('.', ' ').split("\\s+");
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (result.length() > 0) result.append(' ');
            result.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return result.toString();
    }

    private String randomCode(String chars, int length) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < length; i++) result.append(chars.charAt(random.nextInt(chars.length())));
        return result.toString();
    }

    private String randomHex(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        StringBuilder result = new StringBuilder();
        for (byte item : value) result.append(String.format(Locale.US, "%02X", item & 0xFF));
        return result.toString();
    }

    private static long durationSeconds(String value) {
        long result = 0;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(\\d+)([wdhms])").matcher(value == null ? "" : value);
        while (matcher.find()) {
            long n = parseLong(matcher.group(1), 0);
            switch (matcher.group(2).charAt(0)) {
                case 'w': result += n * 604800; break;
                case 'd': result += n * 86400; break;
                case 'h': result += n * 3600; break;
                case 'm': result += n * 60; break;
                case 's': result += n; break;
            }
        }
        return result;
    }

    private static String durationString(long seconds) {
        long days = seconds / 86400; seconds %= 86400;
        long hours = seconds / 3600; seconds %= 3600;
        long minutes = seconds / 60; seconds %= 60;
        StringBuilder result = new StringBuilder();
        if (days > 0) result.append(days).append('d');
        if (hours > 0) result.append(hours).append('h');
        if (minutes > 0) result.append(minutes).append('m');
        if (seconds > 0 || result.length() == 0) result.append(seconds).append('s');
        return result.toString();
    }

    private static String now() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        format.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Jakarta"));
        return format.format(new Date());
    }

    private static String plusDays(int days) {
        return plusDaysFrom(now().substring(0, 10), days);
    }

    private static String plusDaysFrom(String date, int days) {
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            format.setLenient(false);
            Calendar calendar = Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Jakarta"), Locale.US);
            calendar.setTime(format.parse(date));
            calendar.add(Calendar.DAY_OF_MONTH, days);
            return format.format(calendar.getTime());
        } catch (Exception ignored) {
            return plusDays(days);
        }
    }
}
