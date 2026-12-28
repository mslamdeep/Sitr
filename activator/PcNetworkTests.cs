using System;
using System.IO;

namespace Sitr.Activation
{
    // Synthetic observations only. No PowerShell process, adapter or policy changes.
    internal static class PcNetworkTests
    {
        private static void Check(string line, bool root, bool family, bool owned, bool conflict, int exceptions,
                                  bool triple = false, bool pending = false)
        {
            PcDns value = PcNetwork.Parse(line);
            if (value.HasRoot != root || value.Family != family || value.Owned != owned ||
                value.Conflict != conflict || value.Exceptions != exceptions ||
                value.Triple != triple || value.TriplePending != pending)
                throw new Exception("Unexpected PC DNS policy state: " + line);
        }

        internal static void Run()
        {
            Check("SITR2|none|none|none|off|0", false, false, false, false, 0);
            Check("SITR2|family|family|none|off|5\r\n", true, true, false, false, 5);
            Check("SITR2|family|none|none|off|2", true, true, false, false, 2);
            Check("SITR2|family|family|owned|off|12\n", true, true, true, false, 12);
            Check("SITR2|none|family|owned|off|0", false, false, true, true, 0);
            Check("SITR2|other|family|owned|off|5", true, false, true, true, 5);
            Check("SITR2|family|family|altered|off|0", true, true, false, true, 0);
            Check("SITR2|none|none|altered|off|1", false, false, false, true, 1);
            Check("SITR2|none|other|none|off|0", false, false, false, true, 0);
            Check("SITR2|multiple|multiple|none|off|0", true, false, false, true, 0);
            Check("SITR2|family|multiple|owned|off|1", true, true, true, true, 1);
            Check("SITR2|loop|loop|none|active|5", true, false, false, false, 5, true, true);
            Check("SITR2|loop|loop|owned|active|5", true, false, true, false, 5, true, true);
            Check("SITR2|loop|loop|none|off|5", true, false, false, true, 5);
            Check("SITR2|loop|loop|altered|pending|5", true, false, false, true, 5, false, true);
            Check("SITR2|other|loop|owned|pending|5", true, false, true, true, 5, false, true);
            Check("SITR2|family|family|none|pending|5", true, true, false, true, 5, false, true);
            Check("SITR2|none|none|none|pending|0", false, false, false, true, 0, false, true);
            foreach (string line in new[] { null, "", "SITR2|family|none|owned|off|0", "SITR2|none|other|owned|off|0",
                "SITR2|family|family|Owned|off|0", "SITR2|none|none|none|off|-1", "SITR2|none|none|none|off|00",
                "SITR2|none|none|none|off|2147483648", "SITR2|none|none|none|off|\u0665", "SITR2|family|family|owned|off|1 extra",
                "SITR2|family|family|owned|off|0\nSITR2|none|none|none|off|0", "Warning\nSITR2|none|none|none|off|0",
                "SITR2|family|loop|none|active|0", "SITR2|loop|family|none|active|0",
                "SITR2|loop|loop|altered|active|0", "SITR2|loop|loop|owned|off|0" }) {
                try { PcNetwork.Parse(line); }
                catch (InvalidDataException) { continue; }
                throw new Exception("Accepted an invalid PC DNS policy response.");
            }
        }
    }
}
