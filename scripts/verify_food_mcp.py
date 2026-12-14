"""Verify both the independent stdio client and NutriLog's tool adapter."""
import argparse
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


def verify_protocol(jar):
    messages = [
        {"id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18",
            "capabilities": {}, "clientInfo": {"name": "nutrilog-python-check", "version": "1"}}},
        {"method": "notifications/initialized"},
        {"id": 2, "method": "tools/list"},
        {"id": 3, "method": "tools/call", "params": {"name": "search_foods", "arguments": {"keyword": "米饭"}}},
        {"id": 4, "method": "tools/call", "params": {"name": "search_foods", "arguments": {"keyword": "不存在"}}},
        {"id": 5, "method": "tools/call", "params": {"name": "calculate_nutrition",
            "arguments": {"foodId": 168935, "weightGrams": 150}}},
        {"id": 6, "method": "tools/call", "params": {"name": "calculate_nutrition",
            "arguments": {"foodId": 168935, "weightGrams": -150}}},
    ]
    payload = "".join(json.dumps({"jsonrpc": "2.0", **message}, ensure_ascii=False) + "\n" for message in messages)
    result = subprocess.run(["java", "-jar", str(jar), "--food-mcp-stdio"], input=payload,
                            capture_output=True, text=True, timeout=20, check=True)
    replies = {item["id"]: item["result"] for item in map(json.loads, result.stdout.splitlines())}
    assert set(replies) == set(range(1, 7))
    assert replies[1]["protocolVersion"] == "2025-06-18"
    assert {tool["name"] for tool in replies[2]["tools"]} == {"search_foods", "calculate_nutrition"}
    assert [food["id"] for food in replies[3]["structuredContent"]["data"]] == [169756, 168935]
    assert replies[4]["structuredContent"]["data"] == []
    assert replies[5]["structuredContent"]["data"]["energy"]["amount"] == 195
    assert replies[6]["isError"] and replies[6]["structuredContent"]["status"] == "INVALID_ARGUMENT"


def verify_nutrilog_adapter(jar):
    with TemporaryDirectory(prefix="nutrilog-mcp-") as directory:
        root = Path(directory)
        with ZipFile(jar) as archive:
            for name in archive.namelist():
                if name.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/")):
                    archive.extract(name, root)
        program = root / "VerifyFoodAdapter.java"
        program.write_text("""
import com.nutrilog.agent.FoodAgentTools;
import com.nutrilog.food.FoodService;
import java.math.BigDecimal;
import java.util.List;

class VerifyFoodAdapter {
    public static void main(String[] args) {
        var service = new FoodService(List::of);
        var tools = new FoodAgentTools(service, args[0]);
        if (tools.searchFoods("米饭").data().size() != 2) throw new AssertionError("remote search");
        if (!tools.searchFoods("不存在").data().isEmpty()) throw new AssertionError("empty search");
        if (!"INVALID_ARGUMENT".equals(tools.calculateFoodNutrition(168935L, BigDecimal.ZERO).status()))
            throw new AssertionError("invalid weight");
        var energy = tools.calculateFoodNutrition(168935L, BigDecimal.valueOf(150)).data().energy().amount();
        if (energy.compareTo(BigDecimal.valueOf(195)) != 0) throw new AssertionError("remote nutrition");
    }
}
""")
        subprocess.run(["java", "-cp", f"{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*",
                        str(program), str(jar)], timeout=40, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=lambda path: Path(path).resolve(strict=True))
    args = parser.parse_args()
    verify_protocol(args.jar)
    print("PASS: independent Python MCP client")
    verify_nutrilog_adapter(args.jar)
    print("PASS: NutriLog FoodAgentTools MCP adapter")
