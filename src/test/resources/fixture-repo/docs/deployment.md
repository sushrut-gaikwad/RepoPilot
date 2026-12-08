# Deployment

## Container image

The service is packaged as a Docker image built by CI on every push to `main`.
The image runs as a non-root user and exposes port 8080.

## Database migrations

Migrations run automatically at startup. Never edit a migration that has
already been applied in production; add a new one instead.

## Rollback

To roll back, redeploy the previous image tag. Database migrations are
forward-only, so a rollback must stay compatible with the newer schema.

## Health checks

The load balancer polls `/health` every 10 seconds and removes an instance
after three consecutive failures.
