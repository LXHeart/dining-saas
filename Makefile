.PHONY: help demo-up demo-web demo-down demo-reset docs-check test-admin test-platform test-miniapp

help:
	@echo "make demo-up       启动本地演示栈（MySQL 8 + 后端 + 演示账号；需 Docker）"
	@echo "make demo-web      启动商户后台 :5173 与平台后台 :5174（需 Node 22）"
	@echo "make demo-down     停止演示栈（保留数据卷）"
	@echo "make demo-reset    清空数据卷并重建演示栈"
	@echo "make docs-check    校验路由快照与文档链接"
	@echo "make test-admin / test-platform / test-miniapp  运行三端逻辑测试"

demo-up:
	bash scripts/demo-up.sh

demo-web:
	bash scripts/demo-web.sh

demo-down:
	bash scripts/demo-down.sh

demo-reset:
	bash scripts/demo-up.sh --reset

docs-check:
	python3 docs/tools/inventory.py --check
	python3 docs/tools/check_docs.py --evidence-index docs/testing/external-evidence.json

test-admin:
	cd dining-admin && npm run test:logic

test-platform:
	cd dining-platform && npm run test:logic

test-miniapp:
	cd dining-miniapp && npm run test:logic
