import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Main {
    private static final int PORT = 8080;
    private static final int TOTAL_SEATS = 25;
    private static final int PRICE_PER_PERSON = 12500;
    private static final String ADMIN_PIN = "2029A"; // Change before publishing.
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Map<String, String> MIME_TYPES = new HashMap<>();

    private static Path siteRoot;
    private static Path bookingsFile;
    private static Path receiptsDir;

    static {
        MIME_TYPES.put(".html", "text/html; charset=utf-8");
        MIME_TYPES.put(".css", "text/css; charset=utf-8");
        MIME_TYPES.put(".js", "application/javascript; charset=utf-8");
        MIME_TYPES.put(".png", "image/png");
        MIME_TYPES.put(".jpg", "image/jpeg");
        MIME_TYPES.put(".jpeg", "image/jpeg");
        MIME_TYPES.put(".svg", "image/svg+xml");
        MIME_TYPES.put(".ico", "image/x-icon");
        MIME_TYPES.put(".pdf", "application/pdf");
        MIME_TYPES.put(".doc", "application/msword");
        MIME_TYPES.put(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        MIME_TYPES.put(".bin", "application/octet-stream");
    }

    public static void main(String[] args) throws Exception {
        siteRoot = Paths.get("").toAbsolutePath().normalize();
        bookingsFile = siteRoot.resolve(".bookings.tsv");
        receiptsDir = siteRoot.resolve(".receipts");
        Files.createDirectories(receiptsDir);

        if (!Files.exists(siteRoot.resolve("index.html"))) {
            System.err.println("index.html was not found at: " + siteRoot.resolve("index.html"));
            return;
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/reserve", Main::handleReservation);
        server.createContext("/pay/submit", Main::handlePaymentSubmit);
        server.createContext("/pay", Main::handlePaymentPortal);
        server.createContext("/admin/receipt", Main::handleAdminReceipt);
        server.createContext("/admin/update", Main::handleAdminUpdate);
        server.createContext("/admin", Main::handleAdmin);
        server.createContext("/", Main::handleRequest);
        server.setExecutor(null);
        server.start();

        String url = "http://localhost:" + PORT + "/";
        System.out.println("Beyond the Bend reservation website is running at " + url);
        System.out.println("Admin page: http://localhost:" + PORT + "/admin");
        System.out.println("Default admin PIN: " + ADMIN_PIN + " (change ADMIN_PIN in Main.java before publishing)");
        System.out.println("Press Ctrl+C to stop the server.");

        openBrowser(url);
    }

    private static void handleRequest(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        String requestPath = exchange.getRequestURI().getPath();
        if (requestPath == null || requestPath.equals("/")) {
            sendHtml(exchange, renderIndex(statusFromQuery(exchange.getRequestURI().getRawQuery())));
            return;
        }

        serveFile(exchange, requestPath);
    }

    private static void handleReservation(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            redirect(exchange, "/?status=" + encode("Please submit the reservation form.") + "#reserve");
            return;
        }

        Map<String, String> form = parseForm(exchange);
        int requestedSeats = parseSeatCount(form.get("seatCount"));

        if (requestedSeats < 1 || value(form, "fullName").isEmpty() || value(form, "phone").isEmpty()
                || value(form, "idNumber").isEmpty() || value(form, "paymentMethod").isEmpty()) {
            redirect(exchange, "/?status=" + encode("Please complete all required reservation fields.") + "#reserve");
            return;
        }

        Booking booking;
        synchronized (Main.class) {
            List<Booking> bookings = readBookings();
            int left = TOTAL_SEATS - activeSeatCount(bookings);
            if (requestedSeats > left) {
                String message = "Only " + left + " seat" + (left == 1 ? "" : "s") + " left.";
                redirect(exchange, "/?status=" + encode(message) + "#reserve");
                return;
            }

            booking = Booking.fromForm(form, requestedSeats);
            bookings.add(booking);
            writeBookings(bookings);
        }

        redirect(exchange, "/pay?id=" + encode(booking.id));
    }

    private static void handlePaymentPortal(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String id = query.getOrDefault("id", "");
        Booking booking = findBooking(id);
        if (booking == null) {
            sendHtml(exchange, renderPaymentMissing());
            return;
        }

        sendHtml(exchange, renderPaymentPortal(booking, query.getOrDefault("status", "")));
    }

    private static void handlePaymentSubmit(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            redirect(exchange, "/");
            return;
        }

        PaymentSubmission submission = parsePaymentSubmission(exchange);
        Map<String, String> form = submission.fields;
        String id = value(form, "id");
        String channel = allowed(value(form, "paymentChannel"), "Bank transfer", "Bank transfer", "Cash");
        String reference = value(form, "paymentReference");
        String payerName = value(form, "payerName");
        String note = value(form, "paymentNote");

        if (payerName.isEmpty()) {
            redirect(exchange, "/pay?id=" + encode(id) + "&status=" + encode("Please enter the payer name."));
            return;
        }

        if ("Bank transfer".equals(channel) && reference.isEmpty()) {
            redirect(exchange, "/pay?id=" + encode(id) + "&status=" + encode("Please enter your bank transfer receipt number or reference to continue."));
            return;
        }

        synchronized (Main.class) {
            List<Booking> bookings = readBookings();
            boolean updated = false;
            for (Booking booking : bookings) {
                if (booking.id.equals(id)) {
                    if ("Bank transfer".equals(channel) && !submission.hasReceipt() && booking.receiptFile.isBlank()) {
                        redirect(exchange, "/pay?id=" + encode(id) + "&status=" + encode("Please upload a receipt image or document to validate the bank transfer."));
                        return;
                    }
                    if (submission.hasReceipt()) {
                        booking.receiptFile = saveReceiptFile(booking.id, submission);
                    }
                    booking.paymentChannel = channel;
                    booking.paymentReference = reference;
                    booking.paymentNote = note;
                    booking.payerName = payerName;
                    booking.paymentSubmittedAt = LocalDateTime.now().format(DISPLAY_TIME);
                    booking.paymentStatus = "Pending Review";
                    updated = true;
                    break;
                }
            }
            if (updated) {
                writeBookings(bookings);
                redirect(exchange, "/pay?id=" + encode(id) + "&status=" + encode("Payment details submitted to admin."));
            } else {
                redirect(exchange, "/?status=" + encode("Booking not found.") + "#reserve");
            }
        }
    }

    private static void handleAdmin(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String pin = query.getOrDefault("pin", "");
        String status = query.getOrDefault("status", "");

        if (!ADMIN_PIN.equals(pin)) {
            sendHtml(exchange, renderAdminLogin(status));
            return;
        }

        sendHtml(exchange, renderAdminPage(pin, status));
    }

    private static void handleAdminUpdate(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            redirect(exchange, "/admin");
            return;
        }

        Map<String, String> form = parseForm(exchange);
        String pin = value(form, "pin");
        if (!ADMIN_PIN.equals(pin)) {
            redirect(exchange, "/admin?status=" + encode("Invalid admin PIN."));
            return;
        }

        String id = value(form, "id");
        synchronized (Main.class) {
            List<Booking> bookings = readBookings();
            boolean updated = false;
            for (Booking booking : bookings) {
                if (booking.id.equals(id)) {
                    booking.bookingStatus = allowed(value(form, "bookingStatus"), "Pending", "Confirmed", "Cancelled");
                    booking.paymentStatus = allowed(value(form, "paymentStatus"), "Unpaid", "Pending Review", "Paid", "Refunded");
                    booking.adminNote = value(form, "adminNote");
                    updated = true;
                    break;
                }
            }
            if (updated) {
                writeBookings(bookings);
                redirect(exchange, "/admin?pin=" + encode(pin) + "&status=" + encode("Booking updated."));
            } else {
                redirect(exchange, "/admin?pin=" + encode(pin) + "&status=" + encode("Booking not found."));
            }
        }
    }

    private static void handleAdminReceipt(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String pin = query.getOrDefault("pin", "");
        String id = query.getOrDefault("id", "");
        if (!ADMIN_PIN.equals(pin)) {
            sendText(exchange, 403, "Invalid admin PIN");
            return;
        }

        Booking booking = findBooking(id);
        if (booking == null || booking.receiptFile.isBlank()) {
            sendText(exchange, 404, "Receipt not found");
            return;
        }

        Path file = receiptsDir.resolve(booking.receiptFile).normalize();
        if (!file.startsWith(receiptsDir) || !Files.isRegularFile(file)) {
            sendText(exchange, 404, "Receipt not found");
            return;
        }

        byte[] body = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", contentType(file));
        exchange.getResponseHeaders().set("Content-Disposition", "inline; filename=\"" + booking.receiptFile + "\"");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static String renderIndex(String status) throws IOException {
        int reserved = activeSeatCount(readBookings());
        int left = Math.max(TOTAL_SEATS - reserved, 0);
        int meterWidth = Math.round((reserved * 100f) / TOTAL_SEATS);

        String html = Files.readString(siteRoot.resolve("index.html"), StandardCharsets.UTF_8);
        return html
                .replace("{{SEATS_LEFT}}", String.valueOf(left))
                .replace("{{RESERVED_COUNT}}", String.valueOf(reserved))
                .replace("{{SEAT_METER_WIDTH}}", String.valueOf(meterWidth))
                .replace("{{SEAT_MAX}}", String.valueOf(Math.max(left, 1)))
                .replace("{{FORM_STATUS}}", escapeHtml(status));
    }

    private static String renderAdminLogin(String status) {
        return adminShell("Admin Login", status,
                "<section class=\"admin-panel card\">" +
                        "<div class=\"card-body\">" +
                        "<p class=\"eyebrow\">Organizer access</p>" +
                        "<h1 class=\"admin-title\">Booking Admin</h1>" +
                "<p class=\"admin-muted\">Enter the admin PIN configured in Main.java.</p>" +
                        "<form class=\"row g-3\" action=\"/admin\" method=\"get\">" +
                        "<label class=\"col-12 form-label\">Admin PIN" +
                        "<input class=\"form-control\" type=\"password\" name=\"pin\" required>" +
                        "</label>" +
                        "<div class=\"col-12\"><button class=\"primary-cta btn\" type=\"submit\">Open Admin Page</button></div>" +
                        "</form>" +
                        "</div>" +
                        "</section>");
    }

    private static String renderAdminPage(String pin, String status) {
        List<Booking> bookings = readBookings();
        int activeSeats = activeSeatCount(bookings);
        int paidSeats = paidSeatCount(bookings);
        int unpaidSeats = unpaidSeatCount(bookings);
        int expectedRevenue = paidSeats * PRICE_PER_PERSON;

        StringBuilder rows = new StringBuilder();
        if (bookings.isEmpty()) {
            rows.append("<tr><td colspan=\"12\" class=\"admin-empty\">No bookings yet.</td></tr>");
        } else {
            for (Booking booking : bookings) {
                rows.append("<tr>")
                        .append("<td><strong>").append(escapeHtml(booking.id)).append("</strong><br><small>").append(escapeHtml(booking.createdAt)).append("</small></td>")
                        .append("<td>").append(escapeHtml(booking.fullName)).append("<br><small>").append(escapeHtml(booking.idNumber)).append("</small></td>")
                        .append("<td>").append(escapeHtml(booking.phone)).append("</td>")
                        .append("<td>").append(booking.seatCount).append("</td>")
                        .append("<td>LKR ").append(String.format("%,d", booking.seatCount * PRICE_PER_PERSON)).append("</td>")
                        .append("<td>").append(escapeHtml(booking.paymentMethod)).append("<br><small>").append(paymentSummary(booking, pin)).append("</small></td>")
                        .append("<td>").append(escapeHtml(booking.dietaryNeeds)).append("</td>")
                        .append("<td colspan=\"5\">")
                        .append("<form class=\"admin-row-form\" action=\"/admin/update\" method=\"post\">")
                        .append("<input type=\"hidden\" name=\"pin\" value=\"").append(escapeHtml(pin)).append("\">")
                        .append("<input type=\"hidden\" name=\"id\" value=\"").append(escapeHtml(booking.id)).append("\">")
                        .append(select("bookingStatus", booking.bookingStatus, "Pending", "Confirmed", "Cancelled"))
                        .append(select("paymentStatus", booking.paymentStatus, "Unpaid", "Pending Review", "Paid", "Refunded"))
                        .append("<input class=\"form-control form-control-sm\" name=\"adminNote\" value=\"").append(escapeHtml(booking.adminNote)).append("\" placeholder=\"Admin note\">")
                        .append("<button class=\"btn admin-save\" type=\"submit\">Save</button>")
                        .append("<a class=\"btn admin-pay-link\" href=\"/pay?id=").append(encode(booking.id)).append("\" target=\"_blank\">Pay</a>")
                        .append("</form>")
                        .append("</td>")
                        .append("</tr>");
            }
        }

        String content = "<section class=\"admin-hero\">" +
                "<div><p class=\"eyebrow\">Beyond the Bend</p><h1 class=\"admin-title\">Bookings & Payments</h1>" +
                "<p class=\"admin-muted\">Local admin dashboard. Booking details are saved only in this project folder.</p></div>" +
                "<a class=\"secondary-cta btn\" href=\"/\">Back to Website</a>" +
                "</section>" +
                "<section class=\"admin-stats\">" +
                statCard("Active seats", activeSeats + " / " + TOTAL_SEATS) +
                statCard("Seats left", String.valueOf(Math.max(TOTAL_SEATS - activeSeats, 0))) +
                statCard("Paid seats", String.valueOf(paidSeats)) +
                statCard("Needs review", String.valueOf(pendingPaymentCount(bookings))) +
                statCard("Paid revenue", "LKR " + String.format("%,d", expectedRevenue)) +
                "</section>" +
                "<section class=\"admin-table-card card\"><div class=\"card-body\">" +
                "<div class=\"admin-table-head\"><h2>All reservations</h2><span class=\"stamp\">" + bookings.size() + " bookings</span></div>" +
                "<div class=\"table-responsive\"><table class=\"table admin-table align-middle\">" +
                "<thead><tr><th>Booking</th><th>Name / ID</th><th>Phone</th><th>Seats</th><th>Total</th><th>Payment</th><th>Dietary</th><th colspan=\"5\">Manage</th></tr></thead>" +
                "<tbody>" + rows + "</tbody></table></div>" +
                "</div></section>";

        return adminShell("Bookings & Payments", status, content);
    }

    private static String renderPaymentMissing() {
        return adminShell("Payment Portal", "Booking not found.",
                "<section class=\"payment-shell card\"><div class=\"card-body\">" +
                        "<p class=\"eyebrow\">Payment portal</p>" +
                        "<h1 class=\"admin-title\">Booking not found</h1>" +
                        "<p class=\"admin-muted\">Check the booking ID and try again, or contact the organizer.</p>" +
                        "<a class=\"primary-cta btn\" href=\"/\">Back to Website</a>" +
                        "</div></section>");
    }

    private static String renderPaymentPortal(Booking booking, String status) {
        int total = booking.seatCount * PRICE_PER_PERSON;
        String content = "<section class=\"payment-shell card\"><div class=\"card-body\">" +
                "<div class=\"payment-heading\">" +
                "<div><p class=\"eyebrow\">Secure local payment portal</p><h1 class=\"admin-title\">Complete Payment</h1>" +
                "<p class=\"admin-muted\">Payment details are saved directly to the admin dashboard for organizer review.</p></div>" +
                "<span class=\"stamp\">" + escapeHtml(booking.id) + "</span>" +
                "</div>" +
                "<div class=\"payment-summary\">" +
                statCard("Passenger", booking.fullName) +
                statCard("Seats", String.valueOf(booking.seatCount)) +
                statCard("Amount due", "LKR " + String.format("%,d", total)) +
                statCard("Status", booking.paymentStatus) +
                "</div>" +
                (booking.paymentSubmittedAt.isBlank() ? "" :
                        "<div class=\"admin-alert alert alert-success\">Latest payment submission: " +
                                escapeHtml(booking.paymentChannel) + " / " + escapeHtml(booking.paymentReference) +
                                " at " + escapeHtml(booking.paymentSubmittedAt) + "</div>") +
                "<form class=\"payment-form row g-3\" action=\"/pay/submit\" method=\"post\" enctype=\"multipart/form-data\">" +
                "<input type=\"hidden\" name=\"id\" value=\"" + escapeHtml(booking.id) + "\">" +
                "<label class=\"col-md-6 form-label\">Payer name" +
                "<input class=\"form-control\" name=\"payerName\" value=\"" + escapeHtml(booking.fullName) + "\" required>" +
                "</label>" +
                "<label class=\"col-md-6 form-label\">Payment channel" +
                "<select class=\"form-select\" name=\"paymentChannel\" required>" +
                option("Bank transfer", booking.paymentChannel) +
                option("Cash", booking.paymentChannel) +
                "</select></label>" +
                "<label class=\"col-md-6 form-label\">Receipt / payment reference" +
                "<input class=\"form-control\" name=\"paymentReference\" value=\"" + escapeHtml(booking.paymentReference) + "\" placeholder=\"Bank receipt no, slip no, or cash receipt no\">" +
                "</label>" +
                "<label class=\"col-md-6 form-label\">Receipt image or document <span>(required for bank transfer)</span>" +
                "<input class=\"form-control\" type=\"file\" name=\"receiptFile\" accept=\"image/*,.pdf,.doc,.docx\">" +
                "</label>" +
                "<label class=\"col-md-6 form-label\">Payment note" +
                "<input class=\"form-control\" name=\"paymentNote\" value=\"" + escapeHtml(booking.paymentNote) + "\" placeholder=\"Bank name, branch, sender account note\">" +
                "</label>" +
                (booking.receiptFile.isBlank() ? "" : "<div class=\"col-12 payment-disclaimer\">Receipt already uploaded: " + escapeHtml(booking.receiptFile) + "</div>") +
                "<div class=\"col-12 payment-disclaimer\">" +
                "<strong>Important:</strong> Bank transfers must include a receipt or transfer reference before continuing. Admin will review the submitted payment details before confirming the seat." +
                "</div>" +
                "<div class=\"col-12 form-actions\">" +
                "<button class=\"primary-cta btn\" type=\"submit\">Submit Payment Details</button>" +
                "<a class=\"secondary-cta btn\" href=\"/\">Back to Website</a>" +
                "</div>" +
                "</form></div></section>";
        return adminShell("Payment Portal", status, content);
    }

    private static String adminShell(String title, String status, String content) {
        return "<!DOCTYPE html><html lang=\"en\"><head>" +
                "<meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">" +
                "<title>" + escapeHtml(title) + " | Beyond the Bend</title>" +
                "<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">" +
                "<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>" +
                "<link href=\"https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600;9..144,750&family=Inter:wght@400;500;600;700&family=Roboto+Mono:wght@500;700&display=swap\" rel=\"stylesheet\">" +
                "<link href=\"https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css\" rel=\"stylesheet\">" +
                "<link rel=\"stylesheet\" href=\"/styles.css\">" +
                "</head><body class=\"admin-body\">" +
                "<main class=\"admin-wrap\">" +
                (status.isBlank() ? "" : "<div class=\"admin-alert alert alert-info\">" + escapeHtml(status) + "</div>") +
                content +
                "</main></body></html>";
    }

    private static String statCard(String label, String value) {
        return "<article class=\"admin-stat card\"><div class=\"card-body\"><span>" + escapeHtml(label) + "</span><strong>" + escapeHtml(value) + "</strong></div></article>";
    }

    private static String select(String name, String current, String... options) {
        StringBuilder html = new StringBuilder("<select class=\"form-select form-select-sm\" name=\"").append(name).append("\">");
        for (String option : options) {
            html.append("<option value=\"").append(escapeHtml(option)).append("\"");
            if (option.equals(current)) {
                html.append(" selected");
            }
            html.append(">").append(escapeHtml(option)).append("</option>");
        }
        html.append("</select>");
        return html.toString();
    }

    private static String option(String value, String current) {
        return "<option value=\"" + escapeHtml(value) + "\"" + (value.equals(current) ? " selected" : "") + ">" + escapeHtml(value) + "</option>";
    }

    private static Booking findBooking(String id) {
        for (Booking booking : readBookings()) {
            if (booking.id.equals(id)) {
                return booking;
            }
        }
        return null;
    }

    private static String paymentSummary(Booking booking, String pin) {
        StringBuilder summary = new StringBuilder();
        summary.append(escapeHtml(booking.paymentStatus));
        if (!booking.paymentChannel.isBlank()) {
            summary.append(" / ").append(escapeHtml(booking.paymentChannel));
        }
        if (!booking.paymentReference.isBlank()) {
            summary.append("<br>Ref: ").append(escapeHtml(booking.paymentReference));
        }
        if (!booking.payerName.isBlank()) {
            summary.append("<br>Payer: ").append(escapeHtml(booking.payerName));
        }
        if (!booking.paymentSubmittedAt.isBlank()) {
            summary.append("<br>").append(escapeHtml(booking.paymentSubmittedAt));
        }
        if (!booking.paymentNote.isBlank()) {
            summary.append("<br>Note: ").append(escapeHtml(booking.paymentNote));
        }
        if (!booking.receiptFile.isBlank()) {
            summary.append("<br><a href=\"/admin/receipt?pin=")
                    .append(encode(pin))
                    .append("&id=")
                    .append(encode(booking.id))
                    .append("\" target=\"_blank\">View receipt</a>");
        }
        return summary.toString();
    }

    private static void serveFile(HttpExchange exchange, String requestPath) throws IOException {
        Path file = siteRoot.resolve(requestPath.substring(1)).normalize();
        if (!file.startsWith(siteRoot) || !Files.isRegularFile(file) || file.getFileName().toString().startsWith(".")) {
            sendText(exchange, 404, "Not found");
            return;
        }

        byte[] body = Files.readAllBytes(file);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType(file));
        headers.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static PaymentSubmission parsePaymentSubmission(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase().startsWith("multipart/form-data")) {
            return new PaymentSubmission(parseForm(exchange), "", "", new byte[0]);
        }

        String boundary = "";
        for (String part : contentType.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("boundary=")) {
                boundary = trimmed.substring("boundary=".length());
                if (boundary.startsWith("\"") && boundary.endsWith("\"")) {
                    boundary = boundary.substring(1, boundary.length() - 1);
                }
            }
        }

        PaymentSubmission submission = new PaymentSubmission(new HashMap<>(), "", "", new byte[0]);
        if (boundary.isBlank()) {
            return submission;
        }

        byte[] bytes = exchange.getRequestBody().readAllBytes();
        String body = new String(bytes, StandardCharsets.ISO_8859_1);
        String marker = "--" + boundary;
        for (String rawPart : body.split(java.util.regex.Pattern.quote(marker))) {
            if (rawPart.isBlank() || rawPart.equals("--\r\n") || rawPart.equals("--")) {
                continue;
            }

            int splitAt = rawPart.indexOf("\r\n\r\n");
            if (splitAt < 0) {
                continue;
            }

            String headers = rawPart.substring(0, splitAt);
            String content = rawPart.substring(splitAt + 4);
            if (content.endsWith("\r\n")) {
                content = content.substring(0, content.length() - 2);
            }
            if (content.endsWith("--")) {
                content = content.substring(0, content.length() - 2);
            }

            String name = dispositionValue(headers, "name");
            String fileName = dispositionValue(headers, "filename");
            if (name.isBlank()) {
                continue;
            }

            if (!fileName.isBlank() && "receiptFile".equals(name)) {
                byte[] fileBytes = content.getBytes(StandardCharsets.ISO_8859_1);
                if (fileBytes.length > 0) {
                    submission.receiptOriginalName = fileName;
                    submission.receiptContentType = multipartContentType(headers);
                    submission.receiptBytes = fileBytes;
                }
            } else {
                submission.fields.put(name, content.trim());
            }
        }
        return submission;
    }

    private static String saveReceiptFile(String bookingId, PaymentSubmission submission) throws IOException {
        String extension = receiptExtension(submission.receiptOriginalName, submission.receiptContentType);
        String fileName = bookingId.replaceAll("[^A-Za-z0-9-]", "") + "-" + System.currentTimeMillis() + extension;
        Path target = receiptsDir.resolve(fileName).normalize();
        if (!target.startsWith(receiptsDir)) {
            throw new IOException("Invalid receipt file path");
        }
        Files.write(target, submission.receiptBytes);
        return fileName;
    }

    private static String dispositionValue(String headers, String key) {
        String token = key + "=\"";
        int start = headers.indexOf(token);
        if (start < 0) {
            return "";
        }
        start += token.length();
        int end = headers.indexOf("\"", start);
        return end < 0 ? "" : headers.substring(start, end);
    }

    private static String multipartContentType(String headers) {
        for (String line : headers.split("\r\n")) {
            if (line.toLowerCase().startsWith("content-type:")) {
                return line.substring("content-type:".length()).trim();
            }
        }
        return "application/octet-stream";
    }

    private static String receiptExtension(String originalName, String contentType) {
        String lower = originalName.toLowerCase();
        int dot = lower.lastIndexOf('.');
        String extension = dot >= 0 ? lower.substring(dot) : "";
        if (extension.matches("\\.(png|jpg|jpeg|pdf|doc|docx)")) {
            return extension;
        }
        if ("image/png".equals(contentType)) return ".png";
        if ("image/jpeg".equals(contentType)) return ".jpg";
        if ("application/pdf".equals(contentType)) return ".pdf";
        return ".bin";
    }

    private static Map<String, String> parseForm(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return parseQuery(body);
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> values = new HashMap<>();
        if (query == null || query.isBlank()) {
            return values;
        }

        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = decode(parts[0]);
            String value = parts.length > 1 ? decode(parts[1]) : "";
            values.put(key, value.trim());
        }
        return values;
    }

    private static List<Booking> readBookings() {
        List<Booking> bookings = new ArrayList<>();
        try {
            if (!Files.exists(bookingsFile)) {
                return bookings;
            }
            for (String line : Files.readAllLines(bookingsFile, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    bookings.add(Booking.fromLine(line));
                }
            }
        } catch (Exception error) {
            System.err.println("Could not read bookings: " + error.getMessage());
        }
        return bookings;
    }

    private static void writeBookings(List<Booking> bookings) throws IOException {
        List<String> lines = new ArrayList<>();
        for (Booking booking : bookings) {
            lines.add(booking.toLine());
        }
        Files.write(bookingsFile, lines, StandardCharsets.UTF_8);
    }

    private static int activeSeatCount(List<Booking> bookings) {
        int total = 0;
        for (Booking booking : bookings) {
            if (!"Cancelled".equals(booking.bookingStatus)) {
                total += booking.seatCount;
            }
        }
        return Math.max(0, Math.min(total, TOTAL_SEATS));
    }

    private static int paidSeatCount(List<Booking> bookings) {
        int total = 0;
        for (Booking booking : bookings) {
            if (!"Cancelled".equals(booking.bookingStatus) && "Paid".equals(booking.paymentStatus)) {
                total += booking.seatCount;
            }
        }
        return total;
    }

    private static int unpaidSeatCount(List<Booking> bookings) {
        int total = 0;
        for (Booking booking : bookings) {
            if (!"Cancelled".equals(booking.bookingStatus) && !"Paid".equals(booking.paymentStatus)) {
                total += booking.seatCount;
            }
        }
        return total;
    }

    private static int pendingPaymentCount(List<Booking> bookings) {
        int total = 0;
        for (Booking booking : bookings) {
            if (!"Cancelled".equals(booking.bookingStatus) && "Pending Review".equals(booking.paymentStatus)) {
                total += booking.seatCount;
            }
        }
        return total;
    }

    private static int parseSeatCount(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception error) {
            return 0;
        }
    }

    private static String value(Map<String, String> form, String key) {
        return form.getOrDefault(key, "").trim();
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? "None" : value;
    }

    private static String allowed(String value, String fallback, String... allowedValues) {
        for (String allowedValue : allowedValues) {
            if (allowedValue.equals(value)) {
                return value;
            }
        }
        return fallback;
    }

    private static String statusFromQuery(String query) {
        return parseQuery(query).getOrDefault("status", "");
    }

    private static void sendHtml(HttpExchange exchange, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static void sendText(HttpExchange exchange, int status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(303, -1);
        exchange.close();
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase();
        for (Map.Entry<String, String> type : MIME_TYPES.entrySet()) {
            if (name.endsWith(type.getKey())) {
                return type.getValue();
            }
        }
        return "application/octet-stream";
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String fieldEncode(String value) {
        return Base64.getUrlEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String fieldDecode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception error) {
            System.out.println("Open this URL manually: " + url);
        }
    }

    private static class PaymentSubmission {
        Map<String, String> fields;
        String receiptOriginalName;
        String receiptContentType;
        byte[] receiptBytes;

        PaymentSubmission(Map<String, String> fields, String receiptOriginalName, String receiptContentType, byte[] receiptBytes) {
            this.fields = fields;
            this.receiptOriginalName = receiptOriginalName;
            this.receiptContentType = receiptContentType;
            this.receiptBytes = receiptBytes;
        }

        boolean hasReceipt() {
            return receiptBytes != null && receiptBytes.length > 0 && !receiptOriginalName.isBlank();
        }
    }

    private static class Booking {
        String id;
        String createdAt;
        String fullName;
        String phone;
        String idNumber;
        int seatCount;
        String dietaryNeeds;
        String paymentMethod;
        String bookingStatus;
        String paymentStatus;
        String adminNote;
        String paymentChannel;
        String paymentReference;
        String payerName;
        String paymentSubmittedAt;
        String paymentNote;
        String receiptFile;

        static Booking fromForm(Map<String, String> form, int requestedSeats) {
            LocalDateTime now = LocalDateTime.now();
            Booking booking = new Booking();
            booking.id = "BTB-" + now.format(ID_TIME);
            booking.createdAt = now.format(DISPLAY_TIME);
            booking.fullName = value(form, "fullName");
            booking.phone = value(form, "phone");
            booking.idNumber = value(form, "idNumber");
            booking.seatCount = requestedSeats;
            booking.dietaryNeeds = value(form, "dietaryNeeds");
            booking.paymentMethod = value(form, "paymentMethod");
            booking.bookingStatus = "Pending";
            booking.paymentStatus = "Unpaid";
            booking.adminNote = "";
            booking.paymentChannel = value(form, "paymentMethod");
            booking.paymentReference = "";
            booking.payerName = "";
            booking.paymentSubmittedAt = "";
            booking.paymentNote = "";
            booking.receiptFile = "";
            return booking;
        }

        static Booking fromLine(String line) {
            String[] parts = line.split("\t", -1);
            Booking booking = new Booking();
            booking.id = part(parts, 0);
            booking.createdAt = part(parts, 1);
            booking.fullName = fieldDecode(part(parts, 2));
            booking.phone = fieldDecode(part(parts, 3));
            booking.idNumber = fieldDecode(part(parts, 4));
            booking.seatCount = parseSeatCount(part(parts, 5));
            booking.dietaryNeeds = fieldDecode(part(parts, 6));
            booking.paymentMethod = fieldDecode(part(parts, 7));
            booking.bookingStatus = part(parts, 8).isBlank() ? "Pending" : part(parts, 8);
            booking.paymentStatus = part(parts, 9).isBlank() ? "Unpaid" : part(parts, 9);
            booking.adminNote = fieldDecode(part(parts, 10));
            booking.paymentChannel = fieldDecode(part(parts, 11));
            booking.paymentReference = fieldDecode(part(parts, 12));
            booking.payerName = fieldDecode(part(parts, 13));
            booking.paymentSubmittedAt = fieldDecode(part(parts, 14));
            booking.paymentNote = fieldDecode(part(parts, 15));
            booking.receiptFile = fieldDecode(part(parts, 16));
            if (booking.paymentChannel.isBlank()) {
                booking.paymentChannel = booking.paymentMethod;
            }
            return booking;
        }

        String toLine() {
            return String.join("\t",
                    id,
                    createdAt,
                    fieldEncode(fullName),
                    fieldEncode(phone),
                    fieldEncode(idNumber),
                    String.valueOf(seatCount),
                    fieldEncode(dietaryNeeds),
                    fieldEncode(paymentMethod),
                    bookingStatus,
                    paymentStatus,
                    fieldEncode(adminNote),
                    fieldEncode(paymentChannel),
                    fieldEncode(paymentReference),
                    fieldEncode(payerName),
                    fieldEncode(paymentSubmittedAt),
                    fieldEncode(paymentNote),
                    fieldEncode(receiptFile)
            );
        }

        private static String part(String[] parts, int index) {
            return index < parts.length ? parts[index] : "";
        }
    }
}
