// Writes the program's functions as C text, one after another, each under a line with its address.
//   analyzeHeadless <project folder> <project> -import <file> \
//     -scriptPath re/ghidra -postScript DecompileToC.java <out.c> [address...]
// Without addresses: every function. A project imported before is read with -process <file> -noanalysis.
//@category WatchBridge
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileOptions;
import ghidra.app.decompiler.DecompileResults;
import ghidra.app.script.GhidraScript;
import ghidra.program.model.listing.Function;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

public class DecompileToC extends GhidraScript {
    @Override
    protected void run() throws Exception {
        String[] args = getScriptArgs();
        if (args.length == 0) throw new IllegalArgumentException("usage: DecompileToC.java <out.c> [address...]");
        List<Function> functions = new ArrayList<>();
        if (args.length == 1) {
            for (Function f : currentProgram.getFunctionManager().getFunctions(true)) functions.add(f);
        }
        for (int i = 1; i < args.length; i++) {
            Function f = getFunctionContaining(toAddr(args[i]));
            if (f == null) throw new IllegalArgumentException("no function at " + args[i]);
            functions.add(f);
        }
        int failed = 0;
        DecompInterface decompiler = new DecompInterface();
        try (PrintWriter out = new PrintWriter(args[0], "UTF-8")) {
            // the program's own options: without them, texts reached through constants in the code are not shown
            DecompileOptions options = new DecompileOptions();
            options.grabFromProgram(currentProgram);
            decompiler.setOptions(options);
            decompiler.openProgram(currentProgram);
            for (Function f : functions) {
                DecompileResults r = decompiler.decompileFunction(f, 120, monitor);
                out.println("//----- (" + f.getEntryPoint() + ") " + f.getName());
                if (r.decompileCompleted()) {
                    out.println(r.getDecompiledFunction().getC());
                } else {
                    failed++;
                    out.println("// not decompiled: " + r.getErrorMessage());
                }
            }
        } finally {
            decompiler.dispose();
        }
        println("DecompileToC: " + functions.size() + " functions, " + failed + " failed, written to " + args[0]);
    }
}
