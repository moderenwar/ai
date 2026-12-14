# RTRW-Net Billing System

The web app connects to MikroTik RouterOS through its API service (default TCP port 8728).

## MikroTik profiles

Open **Profile** after connecting a router to create, edit, or remove PPPoE and Hotspot profiles. Upload and download limits are set with Mbps/Kbps sliders and saved to RouterOS. The built-in `default` profile is protected, and profiles assigned to accounts cannot be deleted. Accounts and Hotspot vouchers use the profiles currently listed by the router; profile bandwidth is managed from the Profile screen.

The application server needs PHP with socket support and write access to the system temporary directory for the active router session.

## Router page presets

Open **Pengaturan → Generator Preset Template Halaman** to edit the isolir reference page or Hotspot voucher login page. The editor supports isolated preview, saving, HTML download, JSON export/import, and upload of an HTML/JSON preset. Keep Hotspot's RouterOS variables such as `$(link-login-only)` intact.

Applying a voucher preset uploads `login.html` to each directory used by the router's configured Hotspot servers. The API account needs permission to read Hotspot servers/profiles and create or update RouterOS files.

RouterOS' built-in Web Proxy cannot serve an arbitrary custom HTML document as its response page. Applying the proxy preset enables the app's PROXY isolir mode and redirect rules; it stores the custom HTML for preview/export but does not make the proxy display that HTML. Serving a custom isolir page requires a separate web server reachable by customers and matching firewall/redirect configuration.

## Customer operations

The customer list supports CSV export and preview-before-import. CSV imports are limited to 200 rows per run, require unique usernames, and are sent to RouterOS one account at a time; successful rows are not rolled back if a later row fails. Do not include passwords in exported reports; the customer CSV intentionally omits them.

Payment confirmations made through the app are recorded locally with amount, customer, timestamp, and the new due date. Changes to customers, profiles, payments, and support tickets are recorded in the local audit log. Support tickets can be assigned and moved between Open, In Progress, and Resolved.

**Pengaturan → Data Operasional & Backup** exports/restores app settings, custom presets, tickets, payment history, and audit history. Backups do not include RouterOS configuration, customer passwords, or router credentials. Keep backup files private and store them outside the public web directory. The operation store currently resides in the system temporary directory, so export backups regularly.

WhatsApp reminders remain user-initiated through the customer action; automatic delivery requires an official WhatsApp provider and server-side credentials. Role-based access also requires application operator authentication, which is not provided by the current router-login-only session model. External payment gateways, customer maps, and scheduled message delivery need provider/configuration choices before they can safely be enabled.
