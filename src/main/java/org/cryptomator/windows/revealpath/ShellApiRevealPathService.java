package org.cryptomator.windows.revealpath;

import org.cryptomator.integrations.common.OperatingSystem;
import org.cryptomator.integrations.common.Priority;
import org.cryptomator.integrations.revealpath.RevealFailedException;
import org.cryptomator.integrations.revealpath.RevealPathService;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import static java.lang.foreign.MemorySegment.NULL;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static org.cryptomator.windows.capi.shell.Shell_h.*;

@Priority(100)
@OperatingSystem(OperatingSystem.Value.WINDOWS)
public class ShellApiRevealPathService implements RevealPathService {

	@Override
	public void reveal(Path p) throws RevealFailedException {
		boolean isDirectory;
		try {
			isDirectory = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory();
		} catch (IOException e) {
			throw new RevealFailedException(e);
		}

		// the shell functions require COM; RPC_E_CHANGED_MODE means it is already initialized as multithreaded apartment on this thread, which works as well
		int coInitResult = CoInitializeEx(NULL, COINIT_APARTMENTTHREADED() | COINIT_DISABLE_OLE1DDE());
		if (failed(coInitResult) && coInitResult != RPC_E_CHANGED_MODE()) {
			throw new RevealFailedException("combaseapi.h:CoInitializeEx returned HRESULT 0x%08X".formatted(coInitResult));
		}
		try (var arena = Arena.ofConfined()) {
			var path = arena.allocateFrom(p.toAbsolutePath().toString(), UTF_16LE);
			if (isDirectory) {
				openFolder(arena, path);
			} else {
				selectInParentFolder(arena, path);
			}
		} finally {
			if (!failed(coInitResult)) { // every successful CoInitializeEx, including S_FALSE, must be balanced
				CoUninitialize();
			}
		}
	}

	private static void openFolder(Arena arena, MemorySegment path) throws RevealFailedException {
		var result = ShellExecuteW(NULL, arena.allocateFrom("open", UTF_16LE), path, NULL, NULL, SW_SHOWNORMAL());
		// the result is a pseudo HINSTANCE: values up to 32 are error codes
		if (Long.compareUnsigned(result.address(), 32) <= 0) {
			throw new RevealFailedException("shellapi.h:ShellExecuteW returned error code " + result.address());
		}
	}

	private static void selectInParentFolder(Arena arena, MemorySegment path) throws RevealFailedException {
		var pidlPointer = arena.allocate(C_POINTER);
		int result = SHParseDisplayName(path, NULL, pidlPointer, 0, NULL);
		if (failed(result)) {
			throw new RevealFailedException("shlobj_core.h:SHParseDisplayName returned HRESULT 0x%08X".formatted(result));
		}
		var pidl = pidlPointer.get(C_POINTER, 0);
		try {
			// without child items, the pidl itself is selected in its parent folder
			result = SHOpenFolderAndSelectItems(pidl, 0, NULL, 0);
			if (failed(result)) {
				throw new RevealFailedException("shlobj_core.h:SHOpenFolderAndSelectItems returned HRESULT 0x%08X".formatted(result));
			}
		} finally {
			ILFree(pidl);
		}
	}

	// equivalent of the FAILED macro
	private static boolean failed(int hresult) {
		return hresult < 0;
	}

	@Override
	public boolean isSupported() {
		return true;
	}
}
