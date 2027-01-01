# CycloneDX 1.5 JSON Schema（随仓库校验用）

来源：CycloneDX 官方规范仓库 `https://github.com/CycloneDX/specification` 的 `schema/` 目录（Apache License 2.0），获取日期 2027-01-01。

| 文件 | SHA-256 |
| --- | --- |
| `bom-1.5.schema.json` | `2d956c1d05c092695457a91f3b5c57c749793c013ec224a0935807cfc8ae4480` |
| `jsf-0.82.schema.json` | `8bae002c25e723db7ee1f26afde680ae1a2b1a8f6b4b4b0fd65dc3becb090aae` |
| `spdx.schema.json` | `4b345e2329f209f34e960ae2a8e7cb46a166907e6a45e94978565925dc47b359` |

由 `tools/verify-sbom-schema.py` 加载，用于对发布 SBOM 做官方 Draft-07 JSON Schema 校验（需要 Python 包 `jsonschema`）。本目录仅用于工程校验，不随发布构件分发。
