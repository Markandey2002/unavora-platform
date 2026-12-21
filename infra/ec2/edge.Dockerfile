# Edge image: nginx (TLS, reverse proxy to the Next.js server, approved public media) plus the deployment bundle
# (compose.yaml, deploy.sh, backup.sh, …) that the EC2 instance copies out of /bundle. One immutable tag per commit,
# so the nginx config and the deployment scripts always match the application images they were released with.
FROM nginx:1.30-alpine
# Pick up Alpine security fixes published after the base image was built.
RUN apk upgrade --no-cache
RUN rm -f /etc/nginx/conf.d/default.conf && mkdir -p /etc/nginx/unavora/templates
COPY nginx/http-only.conf nginx/https.conf nginx/proxy.conf /etc/nginx/unavora/
COPY nginx/tls.conf nginx/security-headers.conf /etc/nginx/unavora/templates/
COPY --chmod=0755 nginx/40-unavora-tls.sh /docker-entrypoint.d/40-unavora-tls.sh
COPY --chmod=0755 bundle/ /bundle/
