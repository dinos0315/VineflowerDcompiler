# Vineflower Decompiler

A JavaFX desktop application for browsing and decompiling Java `.class` and `.jar` files using [Vineflower](https://github.com/Vineflower/vineflower).

## Features

- Browse and open Java `.class` and `.jar` files.
- Decompile Java bytecode using Vineflower.
- Preview decompiled Java source code.
- Handle nested JAR archives.
- Export decompiled results as ZIP archives.
- Display JAR metadata, including file size, class count, and signature-related files.
- Includes basic archive safety checks to help prevent unsafe extraction paths and excessively large nested archives.

## Requirements

- Java Development Kit (JDK) 21 or later.
- Windows, Linux, or macOS.
- Internet connection for the initial Gradle dependency download.

## Getting Started

### 1. Clone the repository

```bash
git clone https://github.com/dinos0315/VineflowerDecompiler.git
```

Replace `YOUR_REPOSITORY_URL` with your GitHub repository URL.

### 2. Open the project folder

```bash
cd VineflowerDecompiler_es
```

### 3. Run the application

**Windows:**

```bat
gradlew.bat run
```

**Linux / macOS:**

```bash
chmod +x gradlew
./gradlew run
```

Gradle will automatically download the required dependencies and launch the application.

## Building

To build the application:

**Windows:**

```bat
gradlew.bat build
```

**Linux / macOS:**

```bash
./gradlew build
```

To create an application distribution:

**Windows:**

```bat
gradlew.bat installDist
```

**Linux / macOS:**

```bash
./gradlew installDist
```

## Technologies

- Java 21
- JavaFX 21
- Gradle
- Vineflower 1.12.0
- RichTextFX 0.11.5

## Third-Party Libraries

This project uses third-party libraries, including:

- [Vineflower](https://github.com/Vineflower/vineflower)
- [RichTextFX](https://github.com/FXMisc/RichTextFX)
- [OpenJFX](https://openjfx.io/)

Each third-party library remains subject to its own license.

## License

This project is licensed under the MIT License. See the [LICENSE](LICENSE) file for details.
