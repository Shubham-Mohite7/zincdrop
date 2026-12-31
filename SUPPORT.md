# Support & Troubleshooting

Need help using ZincDrop or troubleshooting a transfer between two phones? Check the common solutions below before opening an issue.

## Common Questions

### 1. Phones cannot find each other or connection times out
- Ensure **Wi-Fi** is enabled on both phones (you do not need to be connected to a router or internet).
- Verify that **Nearby Wi-Fi Devices** (Android 13+) or **Location** (Android 12 and older) is allowed under **Settings > Permissions**.
- Make sure the receiver tapped **Receive** first so the radar is active (`Ready to Receive`).
- If Nearby Search is slow on a specific device, tap **Show QR Code** on the receiver and use **Scan QR** on the sender for instant direct credentials.

### 2. In-app update says "Allow Installs & Continue" or fails over an older build
- On Android 8+, allow **Install unknown apps** for ZincDrop when prompted so it can launch updates cleanly.
- If you previously installed an older development build signed with an earlier temporary debug key, uninstall that old build once before installing the new signed release. Future updates will install in place and preserve all app data.

### 3. Where are received files saved?
- By default, verified files save to `Downloads/ZincDrop` and appear in the **History** tab with a 1-tap **Open** button.
- You can pick a custom destination folder anytime in **Settings > Device > Save Location**.

## Getting Help

- **Bug Reports:** Open a [Bug Report](https://github.com/Shubham-Mohite7/zincdrop/issues/new?template=bug_report.md) with both device models, Android versions, and your ZincDrop version.
- **Feature Ideas:** Submit a [Feature Request](https://github.com/Shubham-Mohite7/zincdrop/issues/new?template=feature_request.md).
- **Security Issues:** Follow [SECURITY.md](SECURITY.md).
