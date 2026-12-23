FROM node:26-slim@sha256:a74d637856659a6f5bb7e8e815a0c9c0be1901711ae0d0279c1e8a53e8d0c27e AS build
WORKDIR /ui
COPY frontend/releaseguard-ui/package.json frontend/releaseguard-ui/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/releaseguard-ui/ ./
RUN npm run build

FROM nginx:stable-alpine@sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce
COPY frontend/releaseguard-ui/nginx.conf /etc/nginx/nginx.conf
COPY --from=build /ui/dist /usr/share/nginx/html
USER nginx
