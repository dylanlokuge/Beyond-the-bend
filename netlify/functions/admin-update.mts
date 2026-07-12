import type { Config } from "@netlify/functions";
import { eq } from "drizzle-orm";
import { db } from "../../db/index.js";
import { bookings } from "../../db/schema.js";
import { isAdmin, redirect } from "../lib/admin-shared.mjs";

const bookingStatuses = ["Pending", "Confirmed", "Cancelled"];
const paymentStatuses = ["Unpaid", "Pending Review", "Paid", "Refunded"];

export default async (request: Request) => {
  if (request.method !== "POST") return redirect("/admin");
  if (!await isAdmin(request)) return redirect("/admin?status=Please%20sign%20in%20again.");

  const form = await request.formData();
  const id = String(form.get("id") || "");
  const bookingStatus = String(form.get("bookingStatus") || "");
  const paymentStatus = String(form.get("paymentStatus") || "");
  const adminNote = String(form.get("adminNote") || "").trim();
  if (!id || !bookingStatuses.includes(bookingStatus) || !paymentStatuses.includes(paymentStatus)) {
    return redirect("/admin?status=Invalid%20booking%20update.");
  }

  const updated = await db.update(bookings).set({ bookingStatus, paymentStatus, adminNote, updatedAt: new Date() })
    .where(eq(bookings.id, id)).returning({ id: bookings.id });
  return redirect(`/admin?status=${encodeURIComponent(updated.length ? "Booking updated." : "Booking not found.")}`);
};

export const config: Config = { path: "/admin/update" };
