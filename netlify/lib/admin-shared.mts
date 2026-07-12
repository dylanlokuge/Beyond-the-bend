const PRICE_PER_PERSON = 12_500;

export function escapeHtml(value: unknown) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#039;");
}

export function redirect(location: string, headers: HeadersInit = {}) {
  return new Response(null, {
    status: 303,
    headers: { Location: location, ...headers },
  });
}

export function getAdminPin() {
  return Netlify.env.get("ADMIN_PIN") || "2029A";
}

async function adminToken(pin: string) {
  const bytes = new TextEncoder().encode(`beyond-the-bend:${pin}`);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function isAdmin(request: Request) {
  const cookie = request.headers.get("cookie") || "";
  const token = cookie.match(/(?:^|;\s*)btb_admin=([^;]+)/)?.[1];
  return token === await adminToken(getAdminPin());
}

export async function adminCookie() {
  return `btb_admin=${await adminToken(getAdminPin())}; Path=/admin; HttpOnly; Secure; SameSite=Lax; Max-Age=28800`;
}

export function formatMoney(seats: number) {
  return `LKR ${(seats * PRICE_PER_PERSON).toLocaleString("en-US")}`;
}

export function page(title: string, content: string, status = "") {
  return new Response(`<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>${escapeHtml(title)} | Beyond the Bend</title>
<link rel="preconnect" href="https://fonts.googleapis.com"><link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link href="https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600;9..144,750&family=Inter:wght@400;500;600;700&family=Roboto+Mono:wght@500;700&display=swap" rel="stylesheet">
<link href="https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css" rel="stylesheet"><link rel="stylesheet" href="/styles.css">
</head><body class="admin-body"><main class="admin-wrap">
${status ? `<div class="admin-alert alert alert-info">${escapeHtml(status)}</div>` : ""}${content}
</main></body></html>`, { headers: { "Content-Type": "text/html; charset=utf-8" } });
}
