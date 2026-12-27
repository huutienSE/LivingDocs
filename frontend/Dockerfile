FROM node:24.22.2-bookworm-slim@sha256:01d566e8d94d8c619591d78652babfccd3c6992a3dffa9ed5ab39e11cf6c70e9 AS assets
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY tsconfig.json vite.config.ts index.html ./
COPY src ./src
RUN npm run build

FROM nginx:stable-alpine@sha256:f0727776f9401cbf050049551a438f4a5343b007220b14c9432af54a0bb9a849
COPY nginx.conf /etc/nginx/nginx.conf
COPY --from=assets /build/dist/ /srv/
USER nginx
EXPOSE 8080
ENTRYPOINT ["nginx","-g","daemon off;"]
