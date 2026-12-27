import { Controller, Delete, Param } from "@nestjs/common";
import { Shelf } from "./books/shelf";

@Controller("shelf")
export class ShelfController {
  constructor(private readonly shelf: Shelf) {}

  @Delete(":id")
  remove(@Param("id") id: string) {
    this.shelf.clear();
  }
}
