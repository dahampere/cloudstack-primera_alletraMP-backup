# Build cloudstack-primera_alletraMP-backup (Alletra Virtual Copy BackupProvider) against ACS 4.22.1.1
ACS_REF ?= 4.22.1.1
ACS_DIR ?= $(CURDIR)/../cloudstack
export ACS_REF ACS_DIR

.PHONY: plugin test debs dist clean overlay-test

plugin:
	bash packaging/build-plugin.sh

test: plugin

debs: plugin
	bash packaging/build-debs.sh

dist: debs

overlay-test:
	python3 overlay/4.22.1.1/test_volume_info_json.py
	python3 overlay/4.22.1.1/test_provider_allowlist.py

clean:
	rm -rf dist
