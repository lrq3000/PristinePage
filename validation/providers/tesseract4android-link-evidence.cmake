# Loaded after the top-level project(); defer until the four publisher targets exist.
function(pristinepage_record_ocr_link_inputs)
    foreach(target IN ITEMS jpeg pngx leptonica tesseract)
        target_link_options(${target} PRIVATE
            "LINKER:-Map,${CMAKE_BINARY_DIR}/${target}.map"
            "LINKER:--why-extract=${CMAKE_BINARY_DIR}/${target}.archives.tsv"
            "LINKER:--trace")
    endforeach()
endfunction()

if(CMAKE_CURRENT_SOURCE_DIR STREQUAL CMAKE_SOURCE_DIR)
    cmake_language(DEFER CALL pristinepage_record_ocr_link_inputs)
endif()
