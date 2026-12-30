using System;
using System.Runtime.InteropServices;
using System.Security;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Sitr.Activation
{
    // The 51 ASCII bytes of a wireless pairing invitation fit QR version 4-M.
    // Keep it local. In particular, never put a pairing password in a URI or a string.
    internal static class PairingQr
    {
        private const int Size = 33, Margin = 6, Scale = 5, Side = (Size + 2 * Margin) * Scale;
        private const int Block = 32, Parity = 18;
        private static readonly int[] Format = { 0x5412, 0x5125, 0x5E7C, 0x5B4B, 0x45F9, 0x40CE, 0x4F97, 0x4AA0 };

        internal static BitmapSource Render(string serviceName, SecureString password) {
            if (serviceName == null || serviceName.Length != 17 || !serviceName.StartsWith("studio-", StringComparison.Ordinal))
                throw new ArgumentException("Invalid pairing service.");
            for (int i = 7; i < serviceName.Length; i++)
                if (!AlphaNumeric(serviceName[i])) throw new ArgumentException("Invalid pairing service.");
            if (password == null || password.Length != 16) throw new ArgumentException("Invalid pairing password.");
            return Encode("WIFI:T:ADB;S:" + serviceName + ";P:",password);
        }

        private static BitmapSource Encode(string prefix, SecureString password) {
            var data = new byte[2 * Block];
            var words = new byte[2 * (Block + Parity)];
            var cells = new bool?[Size, Size];
            var pixels = new byte[Side * Side];
            try {
                Payload(data, prefix, password);
                Interleave(data, words);
                int best = Int32.MaxValue;
                for (int mask = 0; mask < Format.Length; mask++) {
                    Array.Clear(cells, 0, cells.Length);
                    Draw(cells, words, mask);
                    int score = Penalty(cells);
                    if (score >= best) continue;
                    best = score;
                    for (int y = 0; y < Side; y++) {
                        int row = y / Scale - Margin;
                        for (int x = 0; x < Side; x++) {
                            int col = x / Scale - Margin;
                            bool dark = row >= 0 && row < Size && col >= 0 && col < Size && cells[col, row].Value;
                            pixels[y * Side + x] = dark ? (byte)0 : (byte)255;
                        }
                    }
                }
                var image = BitmapSource.Create(Side, Side, 96, 96, PixelFormats.Gray8, null, pixels, Side);
                image.Freeze();
                return image;
            } finally {
                Array.Clear(data, 0, data.Length);
                Array.Clear(words, 0, words.Length);
                Array.Clear(cells, 0, cells.Length);
                Array.Clear(pixels, 0, pixels.Length);
            }
        }

        private static bool AlphaNumeric(char c) {
            return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
        }

        private static void Payload(byte[] data, string prefix, SecureString password) {
            int count = prefix.Length + password.Length + 2;
            // Byte mode and an 8-bit length leave the payload shifted by four bits.
            data[0] = (byte)(0x40 | (count >> 4));
            data[1] = (byte)((count & 15) << 4);
            IntPtr secret = Marshal.SecureStringToGlobalAllocUnicode(password);
            try {
                for (int i = 0; i < count; i++) {
                    char c;
                    if (i < prefix.Length) c = prefix[i];
                    else if (i >= count - 2) c = ';';
                    else {
                        c = (char)Marshal.ReadInt16(secret, 2 * (i - prefix.Length));
                        if (!AlphaNumeric(c)) throw new ArgumentException("Invalid pairing password.");
                    }
                    data[i + 1] |= (byte)(c >> 4);
                    data[i + 2] = (byte)((c & 15) << 4);
                }
            } finally { if(secret!=IntPtr.Zero)Marshal.ZeroFreeGlobalAllocUnicode(secret); }
            // The last low nibble is the terminator.
            for (int i = count + 2; i < data.Length; i++)
                data[i] = ((i - count) % 2 == 0) ? (byte)0xEC : (byte)0x11;
        }

        private static byte Multiply(int a, int b) {
            int product = 0;
            while (b != 0) {
                if ((b & 1) != 0) product ^= a;
                b >>= 1;
                a <<= 1;
                if (a >= 256) a ^= 0x11D;
            }
            return (byte)product;
        }

        // Two equally sized Reed-Solomon blocks. Divide by the generator in place,
        // then restore each input byte as soon as its contribution is accounted for.
        private static void Interleave(byte[] data, byte[] words) {
            var generator = new byte[Parity + 1];
            generator[0] = 1;
            for (int degree = 1, root = 1; degree <= Parity; degree++, root = Multiply(root, 2))
                for (int j = degree; j > 0; j--) generator[j] ^= Multiply(generator[j - 1], root);
            for (int i = 0; i < data.Length; i++) words[i] = data[i / 2 + Block * (i % 2)];
            for (int i = 0; i < data.Length; i++) {
                for (int j = 1; j <= Parity; j++) words[i + 2 * j] ^= Multiply(words[i], generator[j]);
                words[i] = data[i / 2 + Block * (i % 2)];
            }
        }

        private static void Finder(bool?[,] cells, int cx, int cy) {
            for (int x = Math.Max(0, cx - 4); x <= Math.Min(Size - 1, cx + 4); x++)
                for (int y = Math.Max(0, cy - 4); y <= Math.Min(Size - 1, cy + 4); y++) {
                    int d = Math.Max(Math.Abs(x - cx), Math.Abs(y - cy));
                    cells[x, y] = d != 2 && d != 4;
                }
        }

        private static void Draw(bool?[,] cells, byte[] words, int mask) {
            Finder(cells, 3, 3);
            Finder(cells, Size - 4, 3);
            Finder(cells, 3, Size - 4);
            for (int i = 8; i < Size - 8; i++) cells[6, i] = cells[i, 6] = i % 2 == 0;
            for (int i = -2; i <= 2; i++)
                for (int j = -2; j <= 2; j++)
                    cells[Size - 7 + i, Size - 7 + j] = Math.Max(Math.Abs(i), Math.Abs(j)) != 1;
            for (int i = 0; i < 15; i++) {
                bool bit = (Format[mask] & (1 << i)) != 0;
                if (i < 8) cells[8, i < 6 ? i : i + 1] = cells[Size - 1 - i, 8] = bit;
                else cells[i == 8 ? 7 : 14 - i, 8] = cells[8, Size - 15 + i] = bit;
            }
            cells[8, Size - 8] = true;
            // Traverse unreserved modules in two-column stripes, then pad seven bits.
            int k = 0;
            bool up = true;
            for (int right = Size - 1; right > 0; right -= 2) {
                if (right == 6) right--;
                for (int row = 0; row < Size; row++) {
                    int y = up ? Size - 1 - row : row;
                    for (int x = right; x >= right - 1; x--) {
                        if (cells[x, y].HasValue) continue;
                        bool bit = k < words.Length * 8 && (words[k / 8] & (128 >> (k % 8))) != 0;
                        cells[x, y] = bit ^ Mask(mask, x, y);
                        k++;
                    }
                }
                up = !up;
            }
        }

        private static bool Mask(int mask, int x, int y) {
            switch (mask) {
                case 0: return (x + y) % 2 == 0;
                case 1: return y % 2 == 0;
                case 2: return x % 3 == 0;
                case 3: return (x + y) % 3 == 0;
                case 4: return (x / 3 + y / 2) % 2 == 0;
                case 5: return x * y % 2 + x * y % 3 == 0;
                case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
                default: return (x * y % 3 + (x + y) % 2) % 2 == 0;
            }
        }

        // A second, perpendicular finder-like run can fool a camera reader into
        // picking a data region in place of a corner. Prefer masks without these.
        private static bool FinderCross(bool?[,] cells, int x, int y) {
            int top = y, bottom = y;
            while (top > 0 && cells[x, top - 1].Value) top--;
            while (bottom < Size - 1 && cells[x, bottom + 1].Value) bottom++;
            return top >= 2 && bottom < Size - 2 && bottom > top && bottom - top <= 3
                && cells[x, top - 2].Value && cells[x, bottom + 2].Value;
        }

        private static int Penalty(bool?[,] cells) {
            int score = 0, dark = 0;
            for (int axis = 0; axis < 2; axis++)
                for (int i = 0; i < Size; i++) {
                    int pattern = 0, run = 0;
                    for (int j = 0; j < Size; j++) {
                        bool bit = (axis == 0 ? cells[i, j] : cells[j, i]).Value;
                        run = bit == ((pattern & 1) != 0) ? run + 1 : 1;
                        if (run >= 5) score += run == 5 ? 3 : 1;
                        pattern = ((pattern << 1) | (bit ? 1 : 0)) & 0x7FF;
                        if (j >= 10 && (pattern == 0x05D || pattern == 0x5D0)) score += 40;
                        if (axis == 1 && j >= 6 && (pattern & 127) == 0x5D && FinderCross(cells, j - 3, i))
                            score += 500;
                        if (axis != 0) continue;
                        if (bit) dark++;
                        if (i > 0 && j > 0 && bit == cells[i - 1, j] && bit == cells[i, j - 1] &&
                            bit == cells[i - 1, j - 1]) score += 3;
                    }
                }
            return score + 10 * (Math.Abs(dark * 20 - Size * Size * 10) / (Size * Size));
        }
    }
}
