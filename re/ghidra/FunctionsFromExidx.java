// Before the analysis (-preScript): marks the start of every function listed in the program's
// .ARM.exidx section (its table for unwinding the stack). The watch's programs have no symbols, and
// without this Ghidra misses functions that are only called through a pointer, such as callbacks.
//@category WatchBridge
import ghidra.app.cmd.disassemble.ArmDisassembleCommand;
import ghidra.app.script.GhidraScript;
import ghidra.program.model.address.Address;
import ghidra.program.model.mem.MemoryBlock;

public class FunctionsFromExidx extends GhidraScript {
    @Override
    protected void run() throws Exception {
        MemoryBlock table = currentProgram.getMemory().getBlock(".ARM.exidx");
        if (table == null) {
            println("FunctionsFromExidx: no .ARM.exidx section");
            return;
        }
        int added = 0;
        for (long at = 0; at + 8 <= table.getSize(); at += 8) {
            Address entry = table.getStart().add(at);
            int offset = getInt(entry) << 1 >> 1;                   // 31 bits, signed, from the entry itself
            Address start = entry.add(offset & ~1);
            MemoryBlock code = currentProgram.getMemory().getBlock(start);
            if (code == null || !code.isExecute() || getFunctionAt(start) != null) continue;
            new ArmDisassembleCommand(start, null, !isArm(start)).applyTo(currentProgram, monitor);
            if (createFunction(start, null) != null) added++;
        }
        println("FunctionsFromExidx: " + added + " functions added");
    }

    /** ARM code (not Thumb): nearly every ARM instruction starts with the condition "always", 0xE. */
    private boolean isArm(Address start) throws Exception {
        return start.getOffset() % 4 == 0 && getInt(start) >>> 28 == 0xE && getInt(start.add(4)) >>> 28 == 0xE;
    }
}
