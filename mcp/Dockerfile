FROM node:22-bookworm-slim

ENV PNPM_HOME=/pnpm
ENV PATH=$PNPM_HOME:$PATH

RUN mkdir -p /pnpm \
    && corepack enable \
    && corepack prepare pnpm@10.13.1 --activate

WORKDIR /app

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml tsconfig.json tsconfig.base.json ./
COPY packages/xiaocan-workflow-mcp/package.json ./packages/xiaocan-workflow-mcp/package.json
RUN pnpm install --filter xiaocan-workflow-mcp... --frozen-lockfile

COPY packages/xiaocan-workflow-mcp ./packages/xiaocan-workflow-mcp
RUN chown -R node:node /app /pnpm

USER node

EXPOSE 7788

CMD ["pnpm", "--filter", "xiaocan-workflow-mcp", "start"]
