# Production image of the Next.js website + staff CRM (standalone output, non-root). Multi-architecture: built for
# linux/arm64 (Graviton EC2) by .github/workflows/deploy-production.yml, linux/amd64 for local checks.
FROM node:22-alpine AS deps
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

FROM node:22-alpine AS build
WORKDIR /app
# Read at build time: the public origin, and the approved-media origin allowed by next/image (next.config.ts).
# Each environment therefore gets its own web image, tagged <sha>-<environment>.
ARG NEXT_PUBLIC_SITE_URL=http://localhost:3000
ARG MEDIA_PUBLIC_URL=http://localhost:8080/api/v1/public/media/
ENV NEXT_PUBLIC_SITE_URL=$NEXT_PUBLIC_SITE_URL \
    MEDIA_PUBLIC_URL=$MEDIA_PUBLIC_URL \
    NEXT_TELEMETRY_DISABLED=1
COPY --from=deps /app/node_modules ./node_modules
COPY . .
RUN npm run build

FROM node:22-alpine
WORKDIR /app
# HOSTNAME: the standalone server binds to it; Docker would otherwise set it to the container id.
ENV NODE_ENV=production \
    NEXT_TELEMETRY_DISABLED=1 \
    PORT=3000 \
    HOSTNAME=0.0.0.0
RUN addgroup -S -g 10002 app && adduser -S -u 10002 -G app app \
 # The runtime only needs `node server.js`. The base image's bundled npm/corepack carry their own dependencies
 # (cross-spawn, tar, …) that the vulnerability scan flags; they are not used at runtime, so they are removed.
 && rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack \
           /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack
COPY --from=build --chown=app:app /app/.next/standalone ./
COPY --from=build --chown=app:app /app/.next/static ./.next/static
COPY --from=build --chown=app:app /app/public ./public
USER app
EXPOSE 3000
CMD ["node", "server.js"]
