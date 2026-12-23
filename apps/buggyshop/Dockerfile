FROM node:26-slim@sha256:a74d637856659a6f5bb7e8e815a0c9c0be1901711ae0d0279c1e8a53e8d0c27e AS build
WORKDIR /shop
COPY apps/buggyshop/package.json apps/buggyshop/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY apps/buggyshop/ ./
RUN npm run build

FROM node:26-slim@sha256:a74d637856659a6f5bb7e8e815a0c9c0be1901711ae0d0279c1e8a53e8d0c27e
ENV NODE_ENV=production
WORKDIR /shop
COPY apps/buggyshop/package.json apps/buggyshop/defects.json ./
COPY apps/buggyshop/server server
COPY --from=build /shop/dist dist
USER node
CMD ["node","server/main.ts"]
