# Build cloudstack-primera_alletraMP-backup (Alletra Virtual Copy BackupProvider) against ACS 4.22.2.0
ACS_REF ?= 4.22.2.0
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
	python3 overlay/$(ACS_REF)/test_volume_info_json.py
	python3 overlay/$(ACS_REF)/test_provider_allowlist.py

clean:
	rm -rf dist
