# Privacy Policy

Narra is built with a privacy-first philosophy. We believe your reading and listening habits should remain entirely private.

## 1. No Data Collection
Narra does not collect, store, or transmit any personal information, usage statistics, or crash reports to any first-party servers. We do not require accounts, and we do not track what you listen to.

## 2. Local Storage
All your data—including your RSS feed list, imported EPUBs, and playback history—is stored locally on your device. This data is never uploaded to any cloud service operated by Narra.

## 3. Third-Party Services
When you use Narra, you may interact with third-party services:
- **RSS Feeds**: When you fetch a feed, your IP address is visible to the server hosting that feed.
  When a feed item has no preview image of its own, Narra may also request that item's article page
  once (the first 512 KB, at most five pages per refresh) to read its published preview image.
- **Favicons and images**: Icons and article images are loaded directly from the addresses published
  by the feed or article. Narra does not route them through a third-party icon service.
- **On-Device AI**: If you use Sherpa-ONNX, synthesis happens entirely on your device and no text is sent to the internet.
- **Cloud TTS Providers (planned)**: Cloud TTS engines are not yet available. If they are added later, choosing one would send the text of the article to that provider for synthesis, subject to that provider's own privacy policy.

## 4. Permissions
- **Internet / Network state**: Used to fetch RSS feeds and web articles, and download TTS models.
- **Foreground service**: Keeps playback (and long model downloads) running while the app is in the background.
- **Notifications**: Shows the playback and download notifications.
- **Wake lock**: Keeps the device awake only while audio is playing.
- **File access**: Narra uses the system file picker to import EPUB files and to save/restore backups, so no broad storage permission is requested.
