CREATE TABLE "bookings" (
	"id" text PRIMARY KEY,
	"full_name" text NOT NULL,
	"phone" text NOT NULL,
	"id_number" text NOT NULL,
	"seat_count" integer NOT NULL,
	"dietary_needs" text DEFAULT '' NOT NULL,
	"payment_method" text NOT NULL,
	"booking_status" text DEFAULT 'Pending' NOT NULL,
	"payment_status" text DEFAULT 'Unpaid' NOT NULL,
	"admin_note" text DEFAULT '' NOT NULL,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL,
	"updated_at" timestamp with time zone DEFAULT now() NOT NULL
);
