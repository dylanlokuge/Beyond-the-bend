import { integer, pgTable, text, timestamp } from "drizzle-orm/pg-core";

export const bookings = pgTable("bookings", {
  id: text().primaryKey(),
  fullName: text("full_name").notNull(),
  phone: text().notNull(),
  idNumber: text("id_number").notNull(),
  seatCount: integer("seat_count").notNull(),
  dietaryNeeds: text("dietary_needs").notNull().default(""),
  paymentMethod: text("payment_method").notNull(),
  bookingStatus: text("booking_status").notNull().default("Pending"),
  paymentStatus: text("payment_status").notNull().default("Unpaid"),
  adminNote: text("admin_note").notNull().default(""),
  createdAt: timestamp("created_at", { withTimezone: true }).notNull().defaultNow(),
  updatedAt: timestamp("updated_at", { withTimezone: true }).notNull().defaultNow(),
});
