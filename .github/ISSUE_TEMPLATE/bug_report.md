name: Bug Report
description: Report a crash, connection error, or UI issue on an Android device
title: "[Bug]: "
labels: ["bug"]
body:
  - type: textarea
    id: summary
    attributes:
      label: What happened?
      description: Describe the issue clearly (pairing, transfer, PIN, save location, or updater).
    validations:
      required: true
  - type: input
    id: devices
    attributes:
      label: Devices & Android Versions
      placeholder: "e.g., Pixel 8 (Android 15) -> Galaxy S23 (Android 14)"
    validations:
      required: true
  - type: input
    id: version
    attributes:
      label: ZincDrop Version
      placeholder: "e.g., v0.1.46 (Build 46)"
    validations:
      required: true
  - type: textarea
    id: steps
    attributes:
      label: Steps to Reproduce
      placeholder: |
        1. Tap Receive on Device A
        2. Tap Send on Device B
        3. ...
    validations:
      required: true
