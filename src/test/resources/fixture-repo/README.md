# Acme Shop

A small online shop backend used as a test fixture for RepoPilot.

## Overview

Customers browse products, place orders and receive a confirmation email.
Inventory is reserved when an order is placed and released if payment fails.

## Setup

1. Install Java 21 and Python 3.12.
2. Start PostgreSQL on port 5432.
3. Run `./gradlew bootRun`.

## Configuration

| Variable | Purpose | Default |
|---|---|---|
| `JWT_SECRET` | HMAC key used to sign access tokens | none, required |
| `JWT_TTL_MINUTES` | Access token lifetime | 30 |
| `SMTP_HOST` | Mail server for order confirmations | localhost |
| `RATE_LIMIT_PER_MINUTE` | Requests per client per minute | 120 |

## Architecture

- `auth` validates bearer tokens on every request (`JwtFilter`) and issues them (`TokenService`).
- `order` holds the checkout logic: pricing, discounts and inventory reservation.
- `inventory` stores stock levels.
- `notify` sends emails.
- `scripts/` has operational Python scripts (sales report, abandoned cart cleanup).
