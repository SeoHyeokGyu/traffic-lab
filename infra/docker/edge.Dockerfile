# 공개 진입점 edge. 프런트엔드를 빌드해 nginx 이미지에 넣는다. 빌드 컨텍스트는 저장소 루트다.
#   docker build -f infra/docker/edge.Dockerfile .
# Node 버전은 frontend/.nvmrc 와 맞춘다. 두 베이스 이미지 모두 멀티 아키텍처(amd64, arm64)다.

FROM node:26-alpine AS build
WORKDIR /src
COPY frontend/package.json frontend/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY frontend ./
RUN npm run build

FROM nginx:1.30-alpine
COPY infra/edge/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
