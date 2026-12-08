"""Delete shopping carts that have been abandoned for more than 14 days.

Runs nightly from cron. Carts with a pending order are never deleted.
"""
import datetime as dt

ABANDONED_AFTER_DAYS = 14


def cutoff(now=None):
    """The timestamp before which an untouched cart counts as abandoned."""
    now = now or dt.datetime.now(dt.timezone.utc)
    return now - dt.timedelta(days=ABANDONED_AFTER_DAYS)


def delete_abandoned(conn, now=None):
    """Delete abandoned carts and return how many were removed."""
    cur = conn.cursor()
    cur.execute(
        "DELETE FROM carts c WHERE c.updated_at < %s "
        "AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.cart_id = c.id AND o.status = 'PENDING')",
        (cutoff(now),),
    )
    conn.commit()
    return cur.rowcount
