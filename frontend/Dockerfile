FROM node:24-alpine AS deps
WORKDIR /app
RUN corepack enable
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile

FROM node:24-alpine AS build
WORKDIR /app
RUN corepack enable
COPY --from=deps /app/node_modules ./node_modules
COPY . .
ARG BACKEND_URL=http://backend:8080
ENV BACKEND_URL=$BACKEND_URL NEXT_TELEMETRY_DISABLED=1
RUN pnpm build

FROM node:24-alpine
WORKDIR /app
RUN addgroup -S yuzplus && adduser -S yuzplus -G yuzplus
ENV NODE_ENV=production TZ=Asia/Tashkent NEXT_TELEMETRY_DISABLED=1
COPY --from=build --chown=yuzplus:yuzplus /app ./
USER yuzplus
EXPOSE 3000
# runtime’da pnpm registry’dan tortilmasin — next to‘g‘ridan-to‘g‘ri
CMD ["node", "node_modules/next/dist/bin/next", "start"]
