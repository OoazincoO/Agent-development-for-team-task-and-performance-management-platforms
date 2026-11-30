# 贡献指南

## 分支

从最新的 `main` 拉出分支，名称使用下面的前缀：

- `feat/`：新功能
- `fix/`：缺陷修复
- `docs/`：文档和仓库说明

## 提交说明

使用 [Conventional Commits](https://www.conventionalcommits.org/zh-hans/v1.0.0/)：

- `feat:` 新功能
- `fix:` 缺陷修复
- `docs:` 文档
- `chore:` 工程杂项
- `refactor:` 行为不变的重构
- `test:` 测试
- `ci:` 持续集成

标题用祈使句，写清这次改动做了什么。

## Pull Request

- 向 `main` 开 Pull Request。不要把功能提交直接推到 `main`
- 至少一名评审通过
- CI 必须通过
- 只允许 squash merge，不使用 merge commit，也不使用 rebase merge
- 合并后删除该分支

## 安全相关改动

`docs/security/**`，以及日后业务后端、LLM 网关中与身份、凭证、加密、出站访问相关的路径，需要安全工程师评审。

评审人的 GitHub handle 还没有写入 `.github/CODEOWNERS`。在真实 handle 填上之前，不要开启 “Require review from Code Owners”。
