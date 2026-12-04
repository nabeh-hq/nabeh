const fs = require('fs');
const path = require('path');

const srcDir = path.resolve(__dirname, 'dist/nabeh-ui/browser');
const destDir = path.resolve(__dirname, '../resources/META-INF/resources/nabeh');

if (!fs.existsSync(srcDir)) {
  console.error(`Source directory does not exist: ${srcDir}`);
  process.exit(1);
}

// Ensure destination exists
if (!fs.existsSync(destDir)) {
  fs.mkdirSync(destDir, { recursive: true });
}

// Remove old files in destDir
const existingFiles = fs.readdirSync(destDir);
for (const file of existingFiles) {
  const fullPath = path.join(destDir, file);
  fs.rmSync(fullPath, { recursive: true, force: true });
}

// Copy recursively from srcDir to destDir
function copyRecursive(src, dest) {
  const stats = fs.statSync(src);
  if (stats.isDirectory()) {
    if (!fs.existsSync(dest)) {
      fs.mkdirSync(dest, { recursive: true });
    }
    const entries = fs.readdirSync(src);
    for (const entry of entries) {
      copyRecursive(path.join(src, entry), path.join(dest, entry));
    }
  } else {
    fs.copyFileSync(src, dest);
  }
}

copyRecursive(srcDir, destDir);
console.log(`Successfully copied Angular build artifacts to ${destDir}`);

