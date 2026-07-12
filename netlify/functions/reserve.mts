import type { Config } from "@netlify/functions";
import { sql } from "drizzle-orm";
import { db } from "../../db/index.js";
import { bookings } from "../../db/schema.js";
import { redirect } from "../lib/admin-shared.mjs";

const MAX_SEATS = 25;

export default async (request: Request) => {
  if (request.method !== "POST") return new Response("Method not allowed", { status: 405 });

  const form = await request.formData();
  const fullName = String(form.get("fullName") || "").trim();
  const phone = String(form.get("phone") || "").trim();
  const idNumber = String(form.get("idNumber") || "").trim();
  const dietaryNeeds = String(form.get("dietaryNeeds") || "").trim();
  const paymentMethod = String(form.get("paymentMethod") || "").trim();
  const seatCount = Number.parseInt(String(form.get("seatCount") || "1"), 10);

  if (!fullName || !phone || !idNumber || !["Bank transfer", "Cash"].includes(paymentMethod) || !Number.isInteger(seatCount) || seatCount < 1) {
    return redirect("/?status=Please%20complete%20all%20required%20booking%20details.#reserve");
  }

  const [{ reserved }] = await db.select({ reserved: sql<number>`coalesce(sum(${bookings.seatCount}), 0)::int` })
    .from(bookings).where(sql`${bookings.bookingStatus} <> 'Cancelled'`);
  if (reserved + seatCount > MAX_SEATS) {
    return redirect("/?status=There%20are%20not%20enough%20seats%20remaining.#reserve");
  }

  const id = `BTB-${Date.now().toString(36).toUpperCase()}`;
  await db.insert(bookings).values({ id, fullName, phone, idNumber, seatCount, dietaryNeeds, paymentMethod });
  return redirect(`/?status=${encodeURIComponent(`Booking ${id} was sent to admin.`)}#reserve`);
};

export const config: Config = { path: "/reserve" };
