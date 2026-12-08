"""Generate a daily sales report as CSV from the orders table.

Usage: python sales_report.py --date 2026-01-31 --out report.csv
"""
import argparse
import csv
import datetime as dt
from collections import defaultdict


def load_orders(conn, day):
    """Return paid and shipped orders created on the given day."""
    start = dt.datetime.combine(day, dt.time.min)
    end = start + dt.timedelta(days=1)
    cur = conn.cursor()
    cur.execute(
        "SELECT id, total, status FROM orders "
        "WHERE created_at >= %s AND created_at < %s AND status IN ('PAID', 'SHIPPED')",
        (start, end),
    )
    return cur.fetchall()


def summarize(orders):
    """Count orders and sum revenue per status."""
    counts = defaultdict(int)
    revenue = defaultdict(float)
    for _id, total, status in orders:
        counts[status] += 1
        revenue[status] += float(total)
    return counts, revenue


def write_csv(path, counts, revenue):
    with open(path, "w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["status", "orders", "revenue"])
        for status in sorted(counts):
            writer.writerow([status, counts[status], f"{revenue[status]:.2f}"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--date", type=dt.date.fromisoformat, required=True)
    parser.add_argument("--out", default="report.csv")
    args = parser.parse_args()
    import psycopg  # imported lazily so --help works without the driver

    with psycopg.connect() as conn:
        counts, revenue = summarize(load_orders(conn, args.date))
    write_csv(args.out, counts, revenue)


if __name__ == "__main__":
    main()
