# The full app is not preinstalled. Only its CDSP runtime ships in the image;
# the app itself is installed on demand over PetalAssistantStub from the Petal
# App Center. Models remain in app-private /data once installed.

# The Hexagon CDSP runtime is loaded by FastRPC from a real file, not from the
# APK's native-library zip entry. stage-rom.sh extracts the exact bundled copy.
ifneq ($(wildcard vendor/petal/apps/PetalAssistant/prebuilt/libggml-htp-v81.so),)
PRODUCT_PACKAGES += PetalAssistantHtPDsp
endif
