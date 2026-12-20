using System.Globalization;
using System.IO;
using Microsoft.VisualBasic.FileIO;

namespace CfgStudio;

sealed record PublicSample(string Name, double RelativePeak) {
    public static Dictionary<int, PublicSample> Read() {
        var result = new Dictionary<int, PublicSample>();
        var path = Path.Combine(AppContext.BaseDirectory, "SC88Pro-public-samples.csv");
        if (!File.Exists(path)) return result;
        try {
            using var reader = new TextFieldParser(path, System.Text.Encoding.UTF8);
            reader.SetDelimiters(",");
            if (reader.ReadFields() is not { Length: 11 } header || header[7] != "relative_peak_db") return result;
            while (!reader.EndOfData) {
                var fields = reader.ReadFields();
                if (fields is { Length: 11 } && !string.IsNullOrWhiteSpace(fields[1]) && int.TryParse(fields[0], NumberStyles.Integer, CultureInfo.InvariantCulture, out int program) && program is >= 0 and < 128 &&
                    double.TryParse(fields[7], NumberStyles.Float, CultureInfo.InvariantCulture, out double db) && double.IsFinite(db))
                    result.TryAdd(program, new(fields[1], db));
            }
        } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or MalformedLineException) { result.Clear(); }
        return result;
    }
}
