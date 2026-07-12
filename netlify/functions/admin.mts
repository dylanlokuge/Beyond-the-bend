import type { Config } from "@netlify/functions";
import { desc, eq, sql } from "drizzle-orm";
import { db } from "../../db/index.js";
import { bookings } from "../../db/schema.js";
import { adminCookie, escapeHtml, formatMoney, getAdminPin, isAdmin, page, redirect } from "../lib/admin-shared.mjs";

const bookingStatuses = ["Pending", "Confirmed", "Cancelled"];
const paymentStatuses = ["Unpaid", "Pending Review", "Paid", "Refunded"];

function select(name: string, current: string, options: string[]) {
  return `<select class="form-select form-select-sm" name="${name}">${options.map((option) =>
    `<option${option === current ? " selected" : ""}>${escapeHtml(option)}</option>`).join("")}</select>`;
}

function login(status: string) {
  return page("Admin Login", `<section class="admin-panel card"><div class="card-body">
    <p class="eyebrow">Organizer access</p><h1 class="admin-title">Booking Admin</h1>
    <p class="admin-muted">Enter the organizer PIN to review and manage bookings.</p>
    <form class="row g-3" action="/admin" method="post"><label class="col-12 form-label">Admin PIN
    <input class="form-control" type="password" name="pin" autocomplete="current-password" required></label>
    <div class="col-12"><button class="primary-cta btn" type="submit">Open Admin Page</button></div></form>
  </div></section>`, status);
}

export default async (request: Request) => {
  const url = new URL(request.url);
  const status = url.searchParams.get("status") || "";

  if (request.method === "POST") {
    const form = await request.formData();
    if (String(form.get("pin") || "") !== getAdminPin()) return login("Invalid admin PIN.");
    return redirect("/admin", { "Set-Cookie": await adminCookie() });
  }

  if (request.method !== "GET") return new Response("Method not allowed", { status: 405 });
  if (!await isAdmin(request)) return login(status);

  const allBookings = await db.select().from(bookings).orderBy(desc(bookings.createdAt));
  const [{ activeSeats }] = await db.select({ activeSeats: sql<number>`coalesce(sum(${bookings.seatCount}), 0)::int` })
    .from(bookings).where(sql`${bookings.bookingStatus} <> 'Cancelled'`);
  const paidSeats = allBookings.filter((booking) => booking.paymentStatus === "Paid").reduce((total, booking) => total + booking.seatCount, 0);

  const rows = allBookings.length ? allBookings.map((booking) => `<tr>
    <td><strong>${escapeHtml(booking.id)}</strong><br><small>${escapeHtml(booking.createdAt.toLocaleString("en-GB"))}</small></td>
    <td>${escapeHtml(booking.fullName)}<br><small>${escapeHtml(booking.idNumber)}</small></td>
    <td>${escapeHtml(booking.phone)}</td><td>${booking.seatCount}</td><td>${formatMoney(booking.seatCount)}</td>
    <td>${escapeHtml(booking.paymentMethod)}</td><td>${escapeHtml(booking.dietaryNeeds || "—")}</td>
    <td colspan="4"><form class="admin-row-form" action="/admin/update" method="post">
      <input type="hidden" name="id" value="${escapeHtml(booking.id)}">
      ${select("bookingStatus", booking.bookingStatus, bookingStatuses)}
      ${select("paymentStatus", booking.paymentStatus, paymentStatuses)}
      <input class="form-control form-control-sm" name="adminNote" value="${escapeHtml(booking.adminNote)}" placeholder="Admin note">
      <button class="btn admin-save" type="submit">Save</button>
    </form></td></tr>`).join("") : `<tr><td colspan="11" class="admin-empty">No bookings yet.</td></tr>`;

  return page("Booking Admin", `<section class="admin-hero"><div><p class="eyebrow">Beyond the Bend</p>
    <h1 class="admin-title">Bookings & Payments</h1><p class="admin-muted">Review reservations and update their status.</p></div>
    <a class="secondary-cta btn" href="/">Back to Website</a></section>
    <section class="admin-stats"><article class="admin-stat card"><div class="card-body"><span>Bookings</span><strong>${allBookings.length}</strong></div></article>
    <article class="admin-stat card"><div class="card-body"><span>Active seats</span><strong>${activeSeats} / 25</strong></div></article>
    <article class="admin-stat card"><div class="card-body"><span>Paid seats</span><strong>${paidSeats}</strong></div></article>
    <article class="admin-stat card"><div class="card-body"><span>Paid revenue</span><strong>${formatMoney(paidSeats)}</strong></div></article></section>
    <section class="admin-table-card card"><div class="card-body"><div class="admin-table-head"><h2>Reservations</h2></div>
    <div class="table-responsive"><table class="table admin-table"><thead><tr><th>Booking</th><th>Guest</th><th>Phone</th><th>Seats</th><th>Total</th><th>Payment</th><th>Dietary</th><th colspan="4">Admin controls</th></tr></thead><tbody>${rows}</tbody></table></div>
    </div></section>`, status);
};

export const config: Config = { path: "/admin" };
