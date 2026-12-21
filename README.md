# Frame Extractor

Frame Extractor is an offline Android app for selecting a moment in a local video and saving the decoded frame as a PNG image.

## Features

- Open a video through Android's document picker or share one from another app.
- Scrub the timeline, step through indexed video timestamps, and use fine selection.
- Save PNG files to `Pictures/FrameExtractor` through Android `MediaStore`.
- Choose fine selection and output filename options in Settings.

Video processing uses Android media APIs and works on the selected local video. The app does not require an account or send video content to a server.

## Requirements

- Android Studio with JDK 17
- Android SDK 36
- Android 7.0 (API 24) or newer to install the app

## Build

Open this project in Android Studio and build the `app` configuration. Gradle may download Android build dependencies on first use.

## Privacy

The source repository contains only project files. Do not commit signing keys, passwords, access tokens, local configuration, user videos, or other personal data. See `.gitignore` for excluded local files.
